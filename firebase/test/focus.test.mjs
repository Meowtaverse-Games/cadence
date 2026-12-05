import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { after, before, test } from 'node:test';
import { assertFails, assertSucceeds, initializeTestEnvironment } from '@firebase/rules-unit-testing';
import {
  collection, deleteDoc, doc, getDoc, getDocs, serverTimestamp, setDoc, Timestamp, writeBatch,
} from 'firebase/firestore';

// Same guards as the timetable suite. Each case has a distinct uid: suites may run concurrently.
assert.equal(process.env.GCLOUD_PROJECT, 'demo-cadence');
assert.equal(process.env.FIRESTORE_EMULATOR_HOST, '127.0.0.1:8080');
let env;
let serial = 0;
const ts = (ms) => Timestamp.fromMillis(ms);
const server = serverTimestamp;
before(async () => {
  env = await initializeTestEnvironment({
    projectId: 'demo-cadence',
    firestore: { host: '127.0.0.1', port: 8080,
      rules: await readFile(new URL('../firestore.rules', import.meta.url), 'utf8') },
  });
});
after(async () => { await env?.cleanup(); });

// Unique synthetic owners isolate cases; npm test runs files serially because the timetable suite clears Firestore.
function context() {
  const uid = 'focus-test-' + (++serial);
  const db = env.authenticatedContext(uid).firestore();
  return { uid, db, current: doc(db, 'users/' + uid + '/focus/current'),
    record: (id = 'session01') => doc(db, 'users/' + uid + '/focusSessions/' + id) };
}
const none = (rev = 1, extra = {}) => ({
  schemaVersion: 1, rev, phase: 'none', source: 'api', updatedAt: server(), ...extra,
});
const start = (extra = {}) => ({
  ...none(), phase: 'focus', status: 'running', sessionId: 'session01',
  plannedMinutes: 25, startedAt: server(), runningSince: server(),
  remainingMs: 1500000, activeMs: 0, ...extra,
});
function stored(extra = {}) {
  // Five minutes in the past / twenty minutes to expiry; no sleeps or near-now boundaries.
  const past = Date.now() - 300000;
  return start({ startedAt: ts(past), runningSince: ts(past), updatedAt: ts(past), ...extra });
}
const record = (p, extra = {}) => ({
  schemaVersion: 1, phase: p.phase, plannedMinutes: p.plannedMinutes, startedAt: p.startedAt,
  endedAt: server(), activeMs: 300000, outcome: 'stopped', ...extra,
});
async function seed(c, data, path = c.current.path) {
  await env.withSecurityRulesDisabled(ctx => setDoc(doc(ctx.firestore(), path), data));
}
async function commit(c, next, previousRecord, id = 'session01') {
  const batch = writeBatch(c.db);
  batch.set(c.current, next);
  if (previousRecord) batch.set(c.record(id), previousRecord);
  return batch.commit();
}
function paused(p, extra = {}) {
  return { ...p, rev: p.rev + 1, status: 'paused', pausedAt: server(),
    updatedAt: server(), releasedAt: server(), ...extra };
}
function resume(p, extra = {}) {
  const { pausedAt, releasedAt, ...rest } = p;
  const elapsed = pausedAt.toMillis() - p.runningSince.toMillis();
  return { ...rest, rev: p.rev + 1, status: 'running', updatedAt: server(), runningSince: server(),
    remainingMs: p.remainingMs - elapsed, activeMs: p.activeMs + elapsed, ...extra };
}

test('focus owner can create none or start focus/break using server transforms', async () => {
  for (const data of [none(), start(), start({ phase: 'break', plannedMinutes: 240, remainingMs: 14400000 })]) {
    const c = context();
    await assertSucceeds(commit(c, data));
    assert.equal((await getDoc(c.current)).data().rev, 1);
  }
});
test('focus pause then resume preserves the interval and removes releasedAt', async () => {
  const c = context(), p = stored();
  await seed(c, p);
  await assertSucceeds(commit(c, paused(p)));
  const pause = (await getDoc(c.current)).data();
  await assertSucceeds(commit(c, resume(pause)));
  const result = (await getDoc(c.current)).data();
  assert.equal(result.activeMs + result.remainingMs, 1500000);
  assert.equal('releasedAt' in result, false);
});
test('focus end, replace and clean atomically retain the previous record', async () => {
  for (const mode of ['end', 'replace', 'clean']) {
    const c = context();
    const p = stored(mode === 'clean' ? { runningSince: ts(Date.now() - 1800000),
      startedAt: ts(Date.now() - 1800000) } : {});
    await seed(c, p);
    const next = mode === 'replace' ? start({ rev: 2, sessionId: 'session02', releasedAt: server() })
      : none(2, mode === 'clean' ? {} : { releasedAt: server() });
    const r = record(p, mode === 'clean'
      ? { endedAt: ts(p.runningSince.toMillis() + p.remainingMs), activeMs: 1500000, outcome: 'completed' } : {});
    await assertSucceeds(commit(c, next, r));
    assert.ok((await getDoc(c.record())).exists());
  }
});
for (const phase of ['focus', 'break']) {
  for (const released of [false, true]) {
    test('P3 completed cleanup ' + phase + ' release=' + released, async () => {
      for (const expired of [false, true]) {
        const c = context();
        const since = Date.now() - (expired ? 1800000 : 300000);
        const p = stored({ phase, startedAt: ts(since), runningSince: ts(since) });
        await seed(c, p);
        const r = record(p, { endedAt: ts(since + 1500000), activeMs: 1500000, outcome: 'completed' });
        const write = commit(c, none(2, released ? { releasedAt: server() } : {}), r);
        if (expired && (phase === 'focus' || !released)) await assertSucceeds(write);
        else await assertFails(write);
      }
    });
  }
  test('reject pause after server expiry: ' + phase, async () => {
    const c = context(), p = stored({ phase, runningSince: ts(Date.now() - 1800000) });
    await seed(c, p);
    const n = paused(p);
    if (phase === 'break') delete n.releasedAt;
    await assertFails(commit(c, n));
  });
}
test('can end paused or abandoned paused, and replace break without releasedAt', async () => {
  for (const mode of ['paused', 'abandoned', 'break']) {
    const c = context();
    const since = Date.now() - (mode === 'abandoned' ? 50000000 : 300000);
    const p = stored(mode === 'break' ? { phase: 'break' } : {
      status: 'paused', startedAt: ts(since), runningSince: ts(since),
      pausedAt: ts(since + 120000),
    });
    await seed(c, p);
    await assertSucceeds(commit(c, mode === 'break' ? start({ rev: 2, sessionId: 'session02' }) : none(2),
      record(p, { endedAt: p.pausedAt ?? server(), activeMs: mode === 'break' ? 300000 : 120000 })));
  }
});
test('existing old record allows current-only departure, but deleting it in the batch fails', async () => {
  for (const remove of [false, true]) {
    const c = context(), p = stored();
    await seed(c, p);
    await seed(c, record(p, { endedAt: ts(Date.now() - 60000) }), c.record().path);
    const batch = writeBatch(c.db);
    batch.set(c.current, none(2, { releasedAt: server() }));
    if (remove) batch.delete(c.record());
    await (remove ? assertFails : assertSucceeds)(batch.commit());
  }
});
for (const kind of ['other', 'anonymous']) {
  for (const target of ['current', 'record']) {
    for (const action of ['get', 'list', 'create', 'update', 'delete']) {
      test(kind + ' cannot ' + action + ' focus ' + target, async () => {
        const c = context(), p = stored();
        const path = target === 'current' ? c.current.path : c.record().path;
        if (action !== 'create') await seed(c, target === 'current' ? p :
          record(p, { endedAt: ts(Date.now() - 60000) }), path);
        const db = kind === 'other' ? env.authenticatedContext('other-focus').firestore()
          : env.unauthenticatedContext().firestore();
        const ref = doc(db, path);
        const run = {
          get: () => getDoc(ref), list: () => getDocs(collection(db, path.substring(0, path.lastIndexOf('/')))),
          create: () => setDoc(ref, target === 'current' ? start() : record(p)),
          update: () => setDoc(ref, target === 'current' ? none(2) : record(p)),
          delete: () => deleteDoc(ref),
        };
        await assertFails(run[action]());
      });
    }
  }
}
test('owner may get/list/delete records but cannot update them or list/delete current', async () => {
  const c = context(), p = stored();
  await seed(c, p);
  await assertSucceeds(setDoc(c.record(), record(p)));
  await assertSucceeds(getDoc(c.record()));
  await assertSucceeds(getDocs(collection(c.db, 'users/' + c.uid + '/focusSessions')));
  await assertFails(setDoc(c.record(), record(p)));
  await assertSucceeds(deleteDoc(c.record()));
  await assertFails(deleteDoc(c.current));
  await assertFails(getDocs(collection(c.db, 'users/' + c.uid + '/focus')));
  await assertFails(setDoc(doc(c.db, 'users/' + c.uid + '/focus/other'), none()));
  await assertFails(getDoc(doc(c.db, c.current.path + '/nested/document')));
});
const invalidStart = [
  ['extra key', { extra: 1 }], ['schema', { schemaVersion: 2 }],
  ['schema fraction', { schemaVersion: 1.5 }], ['rev skip', { rev: 2 }],
  ['rev fraction', { rev: 1.5 }], ['rev zero', { rev: 0 }], ['phase', { phase: 'unknown' }],
  ['status', { status: 'unknown' }], ['source', { source: 'other' }],
  ['minutes zero', { plannedMinutes: 0 }], ['minutes 241', { plannedMinutes: 241 }],
  ['minutes fraction', { plannedMinutes: 1.5 }], ['remaining fraction', { remainingMs: 1.5 }],
  ['remaining negative', { remainingMs: -1 }], ['remaining excessive', { remainingMs: 14400001 }],
  ['active fraction', { activeMs: 1.5 }], ['active negative', { activeMs: -1 }],
  ['active excessive', { activeMs: 14400001 }], ['active initially nonzero', { activeMs: 1 }],
  ['client start', { startedAt: ts(0) }], ['client running', { runningSince: ts(0) }],
  ['client update', { updatedAt: ts(0) }], ['initial paused', { status: 'paused', pausedAt: server() }],
  ['initial release', { releasedAt: server() }], ['short id', { sessionId: 'abcdefg' }],
  ['long id', { sessionId: 'a'.repeat(65) }], ['leading underscore', { sessionId: '_abcdefg' }],
  ['id newline', { sessionId: 'abcdefgh\n' }],
];
for (const [name, changes] of invalidStart) {
  test('reject start: ' + name, async () => {
    const c = context();
    await assertFails(commit(c, start(changes)));
  });
}
for (const key of Object.keys(start())) {
  test('reject missing current key ' + key, async () => {
    const c = context(), n = start();
    delete n[key];
    await assertFails(commit(c, n));
  });
}
for (const id of ['abcdefgh', 'a'.repeat(64)]) {
  test('accept session ID length ' + id.length, async () => {
    await assertSucceeds(commit(context(), start({ sessionId: id })));
  });
}
for (const mode of ['skip', 'back', 'extend', 'shorten', 'same', 'no-record', 'no-release', 'client-release',
  'pause-changes-phase', 'pause-changes-minutes', 'pause-changes-start', 'pause-changes-remaining',
  'pause-changes-active', 'pause-changes-running']) {
  test('reject invalid transition ' + mode, async () => {
    const c = context(), p = stored();
    await seed(c, p);
    let n = paused(p), r;
    const changes = {
      skip: { rev: 3 }, back: { rev: 1 }, 'pause-changes-phase': { phase: 'break' },
      'pause-changes-minutes': { plannedMinutes: 24 }, 'pause-changes-start': { startedAt: server() },
      'pause-changes-remaining': { remainingMs: 1400000 }, 'pause-changes-active': { activeMs: 1 },
      'pause-changes-running': { runningSince: server() }, 'client-release': { releasedAt: ts(0) },
    };
    if (changes[mode]) Object.assign(n, changes[mode]);
    if (['same', 'extend', 'shorten'].includes(mode)) n = { ...p, rev: 2, updatedAt: server(),
      remainingMs: p.remainingMs + (mode === 'extend' ? 60000 : mode === 'shorten' ? -60000 : 0) };
    if (mode === 'no-record') n = none(2, { releasedAt: server() });
    if (mode === 'no-release') { n = none(2); r = record(p); }
    await assertFails(commit(c, n, r));
  });
}
for (const phase of ['break', 'paused']) {
  test('reject releasedAt on departure from ' + phase, async () => {
    const c = context(), p = stored(phase === 'break' ? { phase } :
      { status: 'paused', pausedAt: ts(Date.now() - 120000) });
    await seed(c, p);
    await assertFails(commit(c, none(2, { releasedAt: server() }), record(p)));
  });
}
test('reject used new session ID even when its record is deleted in the batch', async () => {
  for (const remove of [false, true]) {
    const c = context(), p = stored();
    await seed(c, record(p, { endedAt: ts(Date.now() - 60000) }), c.record().path);
    const batch = writeBatch(c.db);
    batch.set(c.current, start());
    if (remove) batch.delete(c.record());
    await assertFails(batch.commit());
  }
});
test('reject invalid old current even on replacement with none', async () => {
  const c = context();
  await seed(c, { ...none(), updatedAt: ts(0), extra: true });
  await assertFails(commit(c, none(2)));
});
for (const change of [
  { remainingMs: 0 }, { remainingMs: 123 }, { activeMs: 123 }, { phase: 'break' },
  { plannedMinutes: 24 }, { startedAt: server() }, { runningSince: ts(0) }, { releasedAt: server() },
]) {
  test('reject malformed resume ' + Object.keys(change).join(), async () => {
    const c = context(), p = stored({ status: 'paused', pausedAt: ts(Date.now() - 120000) });
    await seed(c, p);
    await assertFails(commit(c, resume(p, change)));
  });
}
test('reject resume with exhausted remaining', async () => {
  const c = context(), p = stored({ status: 'paused', pausedAt: ts(Date.now() - 60000), remainingMs: 60000 });
  await seed(c, p);
  await assertFails(commit(c, resume(p)));
});
const invalidRecords = [
  { extra: true }, { schemaVersion: 2 }, { phase: 'none' }, { outcome: 'other' },
  { plannedMinutes: 0 }, { plannedMinutes: 241 }, { plannedMinutes: 1.5 },
  { activeMs: -1 }, { activeMs: 1.5 }, { activeMs: 99999999 },
  { startedAt: 'invalid' }, { endedAt: 'invalid' },
];
for (const changes of invalidRecords) {
  test('reject record ' + JSON.stringify(changes), async () => {
    const c = context();
    await assertFails(setDoc(c.record(), record(stored(), changes)));
  });
}
for (const key of Object.keys(record(stored()))) {
  test('reject missing record key ' + key, async () => {
    const c = context(), r = record(stored());
    delete r[key];
    await assertFails(setDoc(c.record(), r));
  });
}
test('record time ordering and exact five-minute allowance', async () => {
  const past = Date.now() - 600000;
  for (const [active, succeeds] of [[360000, true], [360001, false], [0, true]]) {
    const c = context(), p = stored({ startedAt: ts(past) });
    await (succeeds ? assertSucceeds : assertFails)(
      setDoc(c.record(), record(p, { endedAt: ts(past + 60000), activeMs: active })));
  }
  for (const ended of [past - 1, Date.now() + 120000]) {
    const c = context(), p = stored({ startedAt: ts(past) });
    await assertFails(setDoc(c.record(), record(p, { endedAt: ts(ended), activeMs: 0 })));
  }
});

test('break pause and resume have no release transform', async () => {
  const c = context(), p = stored({ phase: 'break' });
  await seed(c, p);
  const n = paused(p);
  delete n.releasedAt;
  await assertSucceeds(commit(c, n));
  await assertSucceeds(commit(c, resume((await getDoc(c.current)).data())));
});
test('cleanup of exhausted paused writes a completed record at endsAt', async () => {
  const c = context(), since = Date.now() - 1800000;
  const p = stored({ status: 'paused', startedAt: ts(since), runningSince: ts(since),
    pausedAt: ts(since + 1500000) });
  await seed(c, p);
  await assertSucceeds(commit(c, none(2),
    record(p, { endedAt: ts(since + 1500000), outcome: 'completed', activeMs: 1500000 })));
});
test('replace paused interval atomically, without releasedAt', async () => {
  const c = context(), since = Date.now() - 300000;
  const p = stored({ status: 'paused', startedAt: ts(since), runningSince: ts(since),
    pausedAt: ts(since + 120000) });
  await seed(c, p);
  await assertSucceeds(commit(c, start({ rev: 2, sessionId: 'session02' }),
    record(p, { endedAt: p.pausedAt, activeMs: 120000 })));
});
function previousShapeCase(shape) {
  const since = Date.now() - 300000;
  const data = shape === 'none' ? { ...none(), updatedAt: ts(0) }
    : stored({ status: 'paused', startedAt: ts(since), runningSince: ts(since),
      pausedAt: ts(since + 120000) });
  const previousRecord = shape === 'none' ? undefined
    : record(data, { endedAt: data.pausedAt, activeMs: 120000 });
  return { data, previousRecord };
}
for (const shape of ['none', 'paused']) {
  // These fields are also read by revision/release/record checks. Missing them cannot
  // isolate focusShape(p), so keep their rejection coverage separate below.
  const transitionInputs = shape === 'none' ? ['rev', 'phase'] : ['rev', 'status', 'sessionId'];
  const shapeKeys = Object.keys(previousShapeCase(shape).data).filter(key => !transitionInputs.includes(key));
  test('valid previous shape permits departure from ' + shape, async () => {
    const c = context(), { data, previousRecord } = previousShapeCase(shape);
    await seed(c, data);
    await assertSucceeds(commit(c, none(2), previousRecord));
  });
  for (const key of [...shapeKeys, 'extra']) {
    test('reject previous shape ' + shape + ': ' + key, async () => {
      const c = context(), { data, previousRecord } = previousShapeCase(shape);
      if (key === 'extra') data.extra = true;
      else delete data[key];
      await seed(c, data);
      // Use the valid original interval's record, independent of the malformed snapshot.
      await assertFails(commit(c, none(2), previousRecord));
    });
  }
  for (const key of transitionInputs) {
    test('reject missing transition inputs ' + shape + ': ' + key, async () => {
      const c = context(), { data, previousRecord } = previousShapeCase(shape);
      delete data[key];
      await seed(c, data);
      await assertFails(commit(c, none(2), previousRecord));
    });
  }
}
test('pausing break drops an old releasedAt rather than retaining it', async () => {
  const c = context(), p = stored({ phase: 'break', releasedAt: ts(Date.now() - 300000) });
  await seed(c, p);
  const n = paused(p, { releasedAt: p.releasedAt });
  await assertFails(commit(c, n));
  delete n.releasedAt;
  await assertSucceeds(commit(c, n));
});
