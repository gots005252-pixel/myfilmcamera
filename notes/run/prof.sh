#!/bin/bash
cd /home/claude; C=$1;I=$2;O=$3;shift 3
bash runx.sh $C $I $O -XX:StartFlightRecording=filename=/home/claude/$O.jfr,settings=profile "$@"
