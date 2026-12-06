# 手動の集中の共通テストケース

仕様は ../../../docs/focus-sessions.md。F1 の Kotlin、F3 の C#、F4 の Swift、
外部の道具が同じ JSON を読む。期待値は実装の出力ではなく仕様から求めた。
データはすべて合成で、description に日本語で判定根拠を書く。

## 形式

1ケース1ファイルの *.json。ファイル名（拡張子なし）と name は一致する。
全 JSON を自動列挙し、0件なら失敗させる。時間割のケースは親ディレクトリにあり変更しない。

timestamp は UTC のエポックミリ秒の整数。入力アダプターは timestamp のミリ秒未満を
切り捨てる。整数は数値の値で判定し、小数部があれば無効。真偽値・文字列を数値に変換しない。
JSON 読み取りの言語差を避けるため、25.0 のような表記はケースに入れない。
文字列とキーは完全一致で比較する。余分なキーを無視しない。

共通の name、description に加え、kind で次の3種類を区別する。

### assessment（判定）

- current: 仕様の文書そのもの。null は文書なし。
- now: 書き手（判定する端末）の時計。
- expected: valid、state（none / running / paused / unclean）、endsAt、
  pausedRemainingMs、pausedActiveMs、blocked、nextBoundary をすべて持つ。
- 無い時刻・値は null。文書なしは有効、無効な文書は state: none でブロック・境目なし。
- endsAt は paused でも記録のために runningSince + remainingMs を返す。
  paused の次の境目にはこれを含めない。nextBoundary は将来の running の終わりと
  猶予の終わり、および241分の上限で未ブロックの集中の開始境目（endsAt − 14,460,000）の最も早いもの（休憩の終わりも含む）。時間割との合成は呼び出し側が行う。
- 文書の検証は形・型・範囲の検証。以前の snapshot が必要な移り変わりの検証ではない。
  releasedAt の由来は単独の文書から判定しない。

### operations（操作、連続した操作）

- current: 最初の文書（null 可）。
- steps: 1個以上の操作。各 step は now、source、operation、expected を持つ。
- writeAt: 省略時は now。サーバーが書き込みを受けた時刻。実効の状態の判断や
  activeMs の見積もりには使わず、出力のサーバー時刻を具体化するときだけ使う。
- operation.type: start / pause / resume / end / clean / toggle。
  start は phase、minutes、sessionId を持つ。toggle は新しく始める場合用の sessionId を持つ。
- expected.applied が true: current（次の文書）、record（null または
  sessionId と fields）、serverTimeFields（サーバー時刻を指定するフィールドの集合）。
  current.* または record.* のパスで記す。record.* は記録の fields 内を指す。
  検証ではサーバー時刻の指定を先に確認し、それを writeAt に置き換えて文書・記録全体を比較する。
- expected.applied が false: reason（invalid_document / invalid_source / invalid_start /
  not_applicable）。変更はなく、次の step も以前の文書から実行する。
- 次の step は前の実際の結果の current を入力にする。累計と残りの計算間違いを
  pause-resume-twice で検出する。
- 記録の存在照会、ID衝突時の再生成、通信、トランザクション、拒否時の再試行はアプリの責務。
  時計ずれケースの結果がルールで受理されることは保証しない。未来の endedAt を伴う
  clean-clock-ahead は、エミュレーターで拒否される書き込みの形を意図的に示す。
- Kotlin の数値演算のオーバーフローは安全に失敗する。プラットフォームの数値表現の
  範囲外は共通ケースの対象外で、Kotlin の API テストで別途確認する。

### id（区間の ID）

sessionId と expected.valid。先頭は英数字、全体8〜64文字で、
残りは英数字・ハイフン・アンダースコアのみ。末尾の改行も拒否する。
生成時は UTC の年月日時分秒 + Z + ハイフン + 英小文字・数字の乱数8文字以上。
乱数のアルゴリズムや生成文字数そのものは共通仕様にしない。

## 主な境界

- end-*、paused-12h-*、paused-exhausted-*、absent: 実効の状態の境界。
- grace-*、block-241m-*、boundary-*、paused-grace: ブロックと次の境目。
- start-*、pause-*、resume-*、end-*、clean-*、replace-running: 成立・不成立と記録の3分類。
- toggle-*: 切り替えの4分岐。
- invalid-*、missing-*、document-id-*: 文書検証。
- *clock*、end-running-*: 書き手とサーバーの時計を分離。
