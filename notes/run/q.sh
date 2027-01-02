#!/bin/bash
# q.sh コマンド… : 重い処理を 1 つずつ（コンパイル・試験・採点の順番待ち）
exec flock /home/claude/.heavy "$@"
