# 今の HEAD を公開の段なしで CI に流す（枝 r3-ci-check）
cd /home/claude/myfilmcamera; git fetch -q origin +refs/heads/r3-ci-check:refs/remotes/origin/r3-ci-check
export GIT_INDEX_FILE=/tmp/ci.idx; git read-tree HEAD; B=$(git rev-parse origin/r3-ci-check:.github/workflows/build.yml); git update-index --cacheinfo 100644,$B,.github/workflows/build.yml
T=$(git write-tree); C=$(git -c user.name=Claude -c user.email=noreply@anthropic.com commit-tree $T -p origin/r3-ci-check -m "検査だけ：$(git rev-parse --short HEAD)"); git push -q origin $C:refs/heads/r3-ci-check; echo $C
