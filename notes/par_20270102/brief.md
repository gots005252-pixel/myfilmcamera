# 共通の手引き（myfilmcamera の各担当。最初に読む）
- 場所：/home/claude/w<担当番号> が自分の作業場所（git worktree、枝は作成済み）。ほかの w* と /home/claude/myfilmcamera は触らない。git clone・fetch しない。push してよいのは自分の枝だけ
- まず w<n>/CLAUDE.md（分担と守ること。ただし「同時に動かすのは 2 担当まで」は今回は利用者の指示で外れている）と /home/claude/roles/<n>.md（担当メモ）。notes は /home/claude/notes_team/notes/ にあり、必要な節だけ grep で
- 持ち場の外のファイルは直さない。公開関数の引数・型も変えない。必要なら返答に「統括へのお願い」として書く
- コードは最小限。頼まれていない整理はしない。コメントの書き方・1 行の詰め方は周りに合わせる（日本語、なぜ を 1 行）
- OpenCV が使える：入口は scan3d/ScanCv.kt（ready、mat、floats、bytes）。Mat は必ず release（端末は 512 MB）。APK は 4.10、手元は 4.9 なので 4.9 と 4.10 の両方にある API だけ。Android の Bitmap などは使わない
- R8 の不具合の予防：長大な 1 関数に double を大量に置かない
## 道具（/home/claude/run/。2 コア・8 GB なので、重い処理は 1 つずつ自動で順番待ちになる）
- コンパイル：`bash /home/claude/run/b.sh /home/claude/c<n> /home/claude/w<n>`（1〜3 分。エラーだけ出る）
- 試験：`bash /home/claude/run/t.sh /home/claude/w<n>`（4〜6 分）。最後に 1 回
- 記録を流す：`cd /home/claude; bash run/five.sh c<n> <接頭辞> S M`（記号は S A M F R。1 件 2.5〜6 分＋順番待ち）。接頭辞は o<n> で始める。出力は /home/claude/<接頭辞><記号>/。切り替えは System.getProperty("s3d.xxx") と runx.sh の末尾の -Ds3d.xxx=…
- 基準（直す前）の出力：/home/claude/b0{S,A,M,F,R}/
- 採点：`bash run/bt.sh <接頭辞> b0`、1 枚ずつの前後：`python3 -I run/pair.py b0S o<n>S`（先に b0 も bt.sh で採点。済みなら b0S/backtest/views.tsv がある）。絵の比較：run/sheet.py。出力のバイト比較：run/cmpr.sh 前 後
- Bash は 1 回 10 分で切れるので、長い処理は run_in_background で流し、完了通知か wait.sh <出力>/done で待つ。ずっと回すポーリングはしない
- 1 記録で効果と害を見てから、害の出そうな別の記録へ。流すのは合計 10 件までを目安に
## 判断
- NCC の 0.01 前後の差は差なし。数値だけで決めず絵も見る。効果のない案は入れない（枝から消し、やめた理由を 1 行残す）。同じ手法で 2 回だめなら考え直し、3 回だめなら止めて報告
- 分身をさらに作らない
## 終わり方
- 枝に commit（`git -c user.name=Claude -c user.email=noreply@anthropic.com commit`）して push。版の番号は上げない。未完成・悪化した物は commit しない
- 返答は 300 字程度：何を入れた／前後の値／やめた案と理由／統括へのお願い／未解決。数値は実際に測った物だけ。測っていない事は「未確認」と書く
