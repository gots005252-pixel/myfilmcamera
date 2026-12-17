# audit_capture: live capture (撮影中) side of the 3D scan, read-only audit (v0.79.0 tree)

Paths relative to app/src/main/java/com/myfilmcamera/scan3d/. E = ScanEngine.kt, C = ScanSharedCamera.kt, A = ScanActivity.kt.
Effort S (<1 h) / M (half day) / L (multi-day). Risk = chance of regressing final accuracy or capture behaviour.
Key architectural fact behind many items: the FINAL model never uses ARCore depth or the live TSDF. refine(t) (E:726-877) reads only
t.boxCenter / t.boxSize (E:783, 840, 870). Live depth/TSDF only feeds (a) the on-screen points, (b) the fallback mesh when refine fails
(kept < 0.15), (c) the "コマ N" counter. Photos (preview JPEG + still) + BA decide the result. The capture side should be tuned for
"get good photos and a box that contains the object", not for depth fusion.

====================================================================================================
## RANKED LIST
 1 A1  Box/anchor drift: design + diagnostics           (accuracy, L/M)
 2 A2  Segment logic judges the wrong moment, live TSDF ignores segments   (logic, M)
 3 A3  "taken 0 saved 0" counters come from a different ScanSharedCamera instance   (counter, S)
 4 A4  Box placement: tap lands BEHIND the object, non-plane fallback, cube coupling, stale tableY   (bug, S-M)
 5 A5  Capture keeps/takes ~4x more stills than refine can use (236 -> 90)   (waste, S-M)
 6 A6  GL frames (60 Hz) are processed as if they were camera frames (30 Hz): double work + doubled stats   (waste/counter, S)
 7 A7  Diag verdict counters mix units (GL frames vs depth frames)   (counter, S)
 8 A8  start() races: phase set before state reset; selector/coverage swapped on worker   (bug, S)
 9 A9  useStill depends on UI-owned stillTaker   (bug, S)
10 A10 Live depth/TSDF path: heavy, guidance-only, TSDF trunc (12 mm) < ARCore depth noise (cm)   (waste/accuracy, M)
Then B (medium) and C (cleanup) items.

====================================================================================================
## A. HIGH VALUE

### A1  Box/anchor drift after tracking recovery  (category: accuracy / logic; effort L overall, first step S; risk M)
- Where: E:612 `anchor = s.createAnchor(Pose.makeTranslation(...))` (free, pose-only anchor, rotation forced to world axes); E:559-576 everything
  (box, points, dome, rel poses, TSDF, photos) is expressed relative to `a.pose`; E:150, 571, 631, 669 recompute `a.pose.inverse().compose(cam.pose)`.
- What: the box is "stuck" to a point in ARCore's world frame, not to the object. A free anchor has no trackable, so ARCore has nothing
  to re-bind it to after relocalisation; after tracking loss the camera pose is corrected against the map but the anchor is not
  (or is corrected differently). Result: rel = anchor^-1 * cam jumps (the 17-33 mm recoveries in the diag) and the box + points visibly shift.
  Because points/box/TSDF share the anchor, they all move together, so the user sees the drawn box slide off the object.
- Why it matters: box affects exposure metering (E:936-937 objectLuma/boxHighLuma use t.boxCenter), ScanMatch.zRange (box*1.3, E:783),
  ScanFloor/ScanPrior (E:840-846), and the live TSDF cut-off. A 30 mm shift on a 0.2 m box already clips the object.
- UNKNOWN to resolve first (cheap, S): is the anchor wrong or the camera wrong after recovery? Add to ScanDiag.recovered:
  world-frame `a.pose` translation/rotation delta across the loss (store a.pose at loss start, compare at first tracking frame),
  `a.trackingState` transitions, and `cam.pose` delta in world frame. If anchor delta ~ 0 and cam jumps -> camera relocalised and anchor stayed
  (anchor needs to follow the map). If anchor delta ~ cam delta -> consistent, rel should not jump, so the jump is real drift of both vs the object.
  Also count frames where `tracking && a.trackingState != TRACKING` (E:577 branch, currently invisible in lostBy; see A7).
- Proposed fixes, in order:
  1. (S) Attach the anchor to the hit trackable: `hit.createAnchor()` when `hit.trackable is Plane` (in-polygon) or DepthPoint, instead of
     `session.createAnchor(Pose)` (E:606-612). Keep the pose-only anchor only as fallback. Trackable anchors are re-posed together with the plane /
     feature map and are what ARCore documents as the stable choice. Risk: the plane itself can be refined/merged mid-scan (the observed 13 mm
     floor offset), which moves the anchor relative to frames already integrated; mitigate by logging anchor pose changes and, if > 5 mm while scanning,
     treating it like a recovery (new segment, see A2).
  2. (S) Give the box headroom so a 30-50 mm shift does not clip the object: grow Tsdf box by ~15 % (or +40 mm each side, +60 mm top) at start() (E:312).
     The final pipeline already re-fits the box from BA points (ScanPrior.grow, E:845-846), so a bigger live box costs only voxels.
  3. (M) Per-segment rigid correction instead of one global anchor: at the end of quarantine (see A2) estimate C_s = small (dx,dz,yaw) alignment
     of the new ARCore depth (or the floor plane + object points) to the existing live TSDF (point-to-TSDF ICP using the SDF gradient;
     floor fixes y/roll/pitch, so only x,z,yaw are free, |dx|,|dz| < 50 mm). Apply rel' = C_s * rel to all following frames and to the box overlay
     (draw box with a.pose * C_s). If ICP inlier ratio is low or |C_s| > 50 mm: start a new segment and RESET the live TSDF (photos are kept,
     BA absorbs them). Risk: ARCore depth is 160x90 motion-stereo with cm noise; the alignment is weak on symmetric objects (box on a plane:
     yaw is poorly constrained). Gate by inlier ratio and fall back to reset.
  4. (S) Segmented live TSDF: keep one Tsdf per segment (<= 24 MB each at 2 M voxels, cap 3), integrate only into the current one, draw only the current.
     Never merge. This removes the double-surface smear after every jump (E:961-967 integrates blindly) at zero accuracy risk because the final
     result does not use the live TSDF.
  5. (S, UX) On a new segment or |C_s| > 15 mm: turn the box amber and show "箱がずれた可能性：物に合わせて箱をタップし直す". Allow re-tap in SCANNING
     (placeBox only runs in AIM/READY today, E:247, 555) which re-creates anchor + Tsdf but keeps photos (they carry their own poses).
     Note photos made before the re-place are anchor-relative to the OLD anchor: store anchor id in PhotoRecord.segment space and convert, or accept
     that BA fixes poses and only the box (a sphere/cube prior) changes. The refine box needs only to contain the object.
  6. (L, not recommended now) Visual relocalisation (feature match last photos vs current frame + PnP). ScanSeg tried this offline and connected 8/40.
- Risk summary: 1 and 2 are low risk. 3/5 touch the coordinate frame of every recorded pose: a bug there corrupts BA initialisation (BA is robust to ~cm).
  Do 0 (diagnostics) + 1 + 2 + 4 first, ship, read the next diag, then decide on 3.

### A2  Segment detection / quarantine / photo selection conflicts  (category: logic; effort M; risk L-M)
- E:150-172 watchTracking:
  a) The jump is judged at the FIRST tracking frame (E:150-168) but `lastGoodRel` is updated only after quarantine (E:170-171). ARCore poses settle
     during the 700 ms quarantine, so the 17-33 mm moves in the diag are the unsettled pose; the real post-settle jump is never measured and
     can silently exceed SEG_MOVE_M. Evaluate the segment decision at the END of quarantine (first frame that returns true), comparing `lastGoodRel`
     with that settled pose.
  b) SEG_MOVE_M (50 mm, ScanParams:89) only applies when gap < 1.5 s; a real hand moves 100+ mm in 1 s, so the translation test cannot distinguish a jump from
     motion and a 30 mm jump is invisible. The rotation test compares MAGNITUDES (|poseDeg - turnDeg| > 3 deg, E:162) so a different axis passes. Use
     the gyro quaternion itself (gq) vs the relative rotation of the two poses (angle of q_pose^-1 * q_gyro).
  c) `segment` is used by refine for exactly two things: the 60/90 cap switch and a log line (E:734-750, 868). Photos tagged segment are
     otherwise treated identically. So today segmentation has near zero effect on the final result, while the live TSDF (which does suffer) ignores it (E:961).
  d) E:165 `if (newSeg && photoCount.get() > 0) segment++` but E:166 diag prints NEW SEGMENT even when the segment was not incremented (counter contradiction).
  e) E:146-149 `if (!tracking)` branch inside watchTracking is dead: watchTracking is only called when `tracking` is true (E:559, 576). The real start-of-loss code
     is the duplicate at E:577-581 (gq reset duplicated at E:147 and E:578).
  f) E:577 treats "camera tracking but anchor not TRACKING" as a loss (sets lostSinceNs, verdict NOT_TRACKING) but `lost` is null and diag.lost() is not
     called (E:553 only runs for camera loss). Anchor STOPPED is permanent: no re-anchor path, scan can never resume.
- Photo/still interplay: while lost+quarantine no frames enter `seen` (processFrame not called), so a still taken just before loss is resolved against
  [last pre-loss frame, first post-quarantine frame]. poseAt (E:885-904) interpolates between them if the gap is < STILL_MAX_GAP_NS (1.5 s, E:1081) i.e. for loss+quarantine < 1.5 s,
  producing a pose halfway across a segment jump; stillfix cannot fully repair a 30 mm error. Store `segment` in Seen and refuse interpolation across segments
  (return nearest-edge or null).
- lastPhoto = null (E:167) forces a photo immediately after quarantine, fine, but that photo is taken with the first settled pose which (per a) may still jump.
- Fix: move decision to end of quarantine (S), quaternion-based rotation check (S), Seen.segment + no cross-segment interpolation (S), segment-aware live TSDF (A1.4, S),
  delete dead branch, make diag.recovered print the actual decision (S). Risk low; the only behavioural change is more segments flagged (harmless since BA takes all).

### A3  Counter contradiction: "shutter ... taken 0 saved 0 failed 0" vs "stills used 236/236"  (category: counter bug; effort S; risk none)
- Cause (high confidence): diag.shutter is read at save time: E:1017 `diag.shutter = shutterInfo()`. `shutterInfo` is `c::summary` of the ScanSharedCamera that
  the CURRENT Activity created (A:177-179). Counters are instance fields of that camera (C:68-70). When the Activity is destroyed and recreated while the kept engine
  survives (BUILDING/PREVIEW; notification tap uses a new task intent, ScanWorkService.kt:44; or Android destroys the backgrounded activity during the 200-400 s refine),
  A:177 builds a NEW ScanSharedCamera whose counters are 0 but whose stillSize is set by open() (hence "yuv 3840x2160 taken 0"). A:215-217 onDestroy resets stillTaker/stillBusy/onLuma
  but not shutterInfo, so the old camera's summary is also left dangling until the new one overwrites it.
  The HANDOFF v0.78.3 note "072220 静止画 taken 0 ... 原因未調査" is almost certainly the same artifact (check that scan's `stills used` line).
- "stills used 236/236" is `withStill.size / all0.size` (E:868, E:740, E:743) = photos having a still / photos kept, computed BEFORE the 60/90 cap. Exported stills are
  `usedIdx = recs` (E:801, E:1034) = 90. Label says "used" but means "available". The 90-in-zip matches `imgs 90/236` on the next line.
- Fix: (S) snapshot camera counters into ScanDiag when SCANNING stops (E:335 stop()) and on each still delivery (taken/saved/failed/last plan), never read the camera at save time;
  engine owns the numbers (count in onStill/maybePhoto). (S) rename: `stills available N/M, used K (exported)`. (S) A:215 also reset `engine.shutterInfo`.

### A4  Box placement: where the box goes and how big it can be  (category: bug / UX / accuracy; effort S-M; risk L)
- E:604-612 hitTest of the tapped pixel. The user taps the OBJECT (guide text E:324 "対象をタップすると、その下の机に..."); the ray through that pixel passes through/behind the object
  and meets the floor plane at an XZ offset of up to (object height / tan(elevation)), e.g. 190 mm tall at 45 deg = ~190 mm. The box centre (anchor XZ) is therefore NOT under the object.
  "最初のタップでも位置が固定できているか疑問" = this. Fix options: (S) take XZ from the DepthPoint/feature hit on the object surface (hits list already contains them
  with depth mode AUTOMATIC) and only Y from the plane; (S) add 1-finger drag in READY to translate the box in XZ (E:274 onDrag only works when `viewing`) and draw a footprint marker;
  (M) after the first ~1 s of SCANNING depth, recentre XZ on the centroid of live points inside the box (TSDF is cheap to recreate that early).
- E:606-607 falls back to `hits.firstOrNull()` (could be a Point/DepthPoint on the object) with no warning, then E:613-615 assumes the anchor Y is the floor. Require a horizontal plane
  hit or tell the user. S.
- Cube coupling: box is a cube (E:312 center = b[1] + size/2) with min 0.2 m (ScanParams:70) and margin of only 2 voxels (E:601; 2*3 mm = 6 mm at 0.2 m).
  Guide says "箱は物にぴったり" (E:325), so the user shrinks to the minimum; a 189 mm tall object + a plane 13 mm off leaves -7 mm headroom -> top clipped (the v0.79.0 incident).
  Fix: separate height from footprint (Tsdf box is axis aligned anyway: boxCenter + boxSize cube, Tsdf.kt:18-35 would need a vector size; M), or at least start with +20 % height and
  add top headroom (S). Also change the guide text to "物より少し大きく".
- E:300-306 onScale rewrites boxBottom using `tableY - margin()`; tableY is only reset in placeBox (E:613) and overwritten by refine (E:847): after a finished scan the engine returns to
  READY with the old anchor (E:417) and a stale tableY (e.g. +13 mm), so the next pinch/start shifts the box by tableY. Also a cancelled refine (BuildCancelled after E:847) leaves tableY changed while
  tsdf is unchanged. Fix: keep the plane-relative floor in a separate `floorY` set only on successful refine and reset it in start()/resetOnWorker(); never reuse for boxBottom. S.
- Thread-safety: onScale runs on the main thread and mutates boxSize/boxBottom while GL draws; benign tearing only (boxBottom swap is atomic; boxSize volatile).
- Risk: low; behaviour change is mostly UX.

### A5  Capture takes and keeps far more stills/photos than refine can use  (category: waste; effort S-M; risk L-M)
- Capture limits: PHOTO_PER_CELL 6 x 61 cells (E:1085, E:1083) = up to 366 photos, each also triggering a 3840x2160 YUV still (C:97, C:206-218 toJpeg ~ 150 ms on the camera thread,
  4-6 MB at ISO 3200) written to cacheDir (C:229). Refine uses at most MAX_REFINE_PHOTOS 60 / MULTI 90 (E:750-752), picked by even TIME index (E:748-752), not by cell or blur.
  Measured: 236 photos kept, 236 stills, 90 used: ~146 stills (~0.6-0.9 GB of cache + CPU/JPEG time + thermal) are discarded at refine time, and 146 preview JPEGs are saved to the zip unused for rebuilds.
- Guidance contradiction: UI text says 60-80 photos is the target (A:332-333) while capture keeps up to 366 and refine caps at 90.
- Selector mismatch: depth KeyframeSelector (1.5 cm / 3 deg, blur 2.0 px at 480 px scale = 8 px at 1920) vs photo selector (3 cm / 5 deg, blur 2.4*1.6 px at 1920 with translation term, E:908-922)
  use different thresholds, different blur formulas (E:659 rotation-only vs E:912 rotation+translation vs diag.motion E:667 a third), and different state. Photos never check gravity/tracking quality (gDeg),
  depth frames do (E:692).
- Blur gate uses PREVIEW exposure (E:927, E:912) although the photo that matters is the STILL with its own exposure (1/250 target, up to 1/30 s in dim light, ScanShutter.kt:17-20). STILL_BLUR_RELAX = 1.6 (E:194, 914)
  is a hand-tuned fudge for this and prune() (E:204-215) replaces photos by preview blur, i.e. it can delete the sharper still. takeStill computes the real plan (C:169) but the engine never sees it.
- Fixes: (S) make capture quota == refine quota: PHOTO_PER_CELL 2 (61*2 = 122) or a global cap of ~100 with quality-ranked eviction; request a still only for photos that are currently in the top-N set,
  and delete the still file when a photo is evicted (already done in prune) — also when a still arrives late for an evicted photo (B1). (S) Pass gDeg into maybePhoto and reject GRAVITY photos.
  (M) Return the Plan from takeStill (or compute it in the engine) and gate on blur = rate * planned still exposure; drop STILL_BLUR_RELAX. (S) Update guide text to the real target.
- Risk: fewer candidates at capture means refine sees fewer photos only if the cap is below what refine takes; keep capture cap >= 90 (e.g. 110) to be safe.

### A6  GL frames are treated as camera frames  (category: waste + counters; effort S; risk none)
- A:246 UpdateMode.LATEST_CAMERA_IMAGE: session.update() returns immediately, so at 60 Hz GL / 30 Hz camera ~half the calls return the same Frame (diag shows "depth same 14945"
  vs new 1147). processFrame (E:647-717) runs fully for duplicates: metadata reads (E:651, 666), two Intrinsics objects (E:652-657), gravity rotateVector (E:661), 5 synchronized diag stats
  (E:664-667: blur, gravity, exposure, iso, motion are double counted, n is 2x), the `a.pose.inverse().compose` again (E:669), then acquireRawDepthImage16Bits (E:682) just to compare timestamps.
  `newCamFrame` (E:671) only protects seen/maybePhoto. diag.glFrames (E:554) and diag.tracking (E:648) are GL frames, printed as "映像N" (ScanDiag.kt:79) and glFrames in the report. `engine.camFrames` (E:538) already counts real frames.
- Fix: at the top of the SCANNING block `if (frame.timestamp == lastFrameTs) return`-style early out (still draw overlay); move all diag stats under newCamFrame; count camFrames in diag.
  Depth can only change with a new camera frame, so the acquireRawDepth call also moves under it (halves JNI calls). Risk: none; stats shift by 2x (note in diag: "statistics now per camera frame").

### A7  Diag verdict/lost counters mix units and omit cases  (category: counter; effort S; risk none)
- verdict NOT_TRACKING is incremented per GL frame at E:580 (and cannot come from E:694 because `true` is passed to judge), while OK/BLUR/GRAVITY/TOO_CLOSE are per DEPTH frame (E:694).
  The reported "OK 373 NOT_TRACKING 416" therefore compares 373 depth frames with 416 GL frames (~7-14 s of loss at 30-60 Hz), not two comparable counts.
- lostBy (E:553) counts only camera TrackingState != TRACKING frames; the anchor-paused branch (E:577) increments NOT_TRACKING but not lostBy, so sum(lostBy) < NOT_TRACKING when the anchor is the problem (useful evidence for A1; currently hidden).
- diag.tracking counts frames that PASSED quarantine (E:648), not "tracking" frames; quarantined frames appear nowhere. glFrames = lost + anchorPaused + quarantine + tracking is not reconstructable.
- diag.recovered prints NEW SEGMENT when no segment was added (A2d). diag.photos counts JPEG writes including replaced photos (ScanDiag.kt:31) while "photos kept" counts survivors.
- Fix: split counters (camLost, anchorPaused, quarantined, tracked, depthNew/Same, verdictOK/BLUR/GRAVITY/TOO_CLOSE, busy) per camera frame/depth frame as documented in one line each. S.

### A8  start() races  (category: real bug; effort S; risk none)
- E:313 sets phase = SCANNING (volatile) BEFORE the resets at E:322-324 run on the main thread (diag.reset, seen.clear, lastPhoto, photoCount.set(0)) and before the worker block
  swaps `tsdf`, `selector`, `coverage` (E:316-318). The GL thread (processFrame E:576) can already run: iterates `seen` (plain ArrayDeque, GL-only) while main calls seen.clear()
  -> ConcurrentModificationException (swallowed by E:576 catch as diag.error); uses the OLD selector/coverage between E:316 (tsdf visible) and E:317-318 (non-volatile fields); coverage.mark on the old
  object is lost. diag.reset() zeroes counters under GL writes.
- Fix: do all resets and create selector/coverage/tsdf on the calling thread first (they are cheap, Tsdf allocates lazily), mark selector/coverage @Volatile, set phase = SCANNING last. S.

### A9  useStill depends on a UI-owned object  (category: real bug; effort S; risk none)
- E:741 `useStill = stillTaker != null && ...`. stillTaker is set by the Activity (A:183) and nulled in onDestroy (A:215). If the user leaves the app during the 200-400 s refine and Android destroys the
  Activity, refine runs with stillTaker == null: stills are ignored (photos fall back to preview), the log says "stills not used", and E:868 also skips shutterInfo. The same applies to maybePhoto (taker) only
  for capture, which is fine. Fix: `useStill = stills.isNotEmpty() && withStill.size >= ...` (engine-owned data). S.

### A10 Live depth/TSDF path: heavy, guidance-only, mis-scaled  (category: waste/accuracy; effort M; risk L)
- Per integrated depth frame on the GL thread: acquireCameraImage + full-resolution NV21 copy (E:703, `nv21` 1163-1179, 3.1 MB at 1920x1080, per-pixel interleave loop), confidence image, depth->float copy.
  Then on the worker: nv21ToRgb at 1/4 (E:965) so 15/16 of the NV21 work is discarded; per-voxel colour projection and blend (Tsdf.kt:106-115). The colours only matter for the fallback mesh (mesh.colors, ScanTexture:234 uses
  the refined mesh's colours, ScanRefine:807 recomputes them from photos). publishPoints no longer uses colour at all (E:989-991, weight classes).
  Fix: (S) build the 1/4 RGB directly from the Image planes (or from the gray/chroma subsample) instead of a full NV21; (S) skip colour integration unless it will matter (e.g. every 3rd frame) or drop it;
  (M) lazily derive fallback colours from photos at stop() only if refine failed.
- NV21 conversion is also done in maybePhoto (E:923) and C:206 toJpeg is a byte-identical copy (dedupe into one helper). When a photo and an accepted depth frame coincide (same frame), the image is acquired and converted twice. Convert once per frame lazily (S).
- Preview extraction E:972-978 runs SurfaceNets.extract on the worker over the whole TSDF every max(800 ms, 6x extract time) and only keeps vertex positions + weights (publishPoints). While it runs the worker is busy, so
  `pending >= 2` (E:696) drops depth frames (diag.busy). Triangles/normals/colours built by SurfaceNets are thrown away. Fix: iterate zero-crossing voxels directly (S-M) or lower the rate when previewMs is large (already 6x).
  The extraction at stop() (E:347) plus publishPoints is wasted when refine succeeds; run it lazily only on fallback/failed refine (S).
- Tsdf.integrate step 1 (Tsdf.kt:58-78) boxes a Long into HashSet and HashMap per ray sample (~14400 px x ~9 samples = ~130k samples, ~260k Long allocations per frame); cache the last key (consecutive samples usually fall in the same 8^3 block) (S).
- Scale: trunc = 4 voxels = 12 mm at the 3 mm voxel floor (Tsdf.kt:21; voxel clamp ScanParams:71) but ARCore 160x90 motion-stereo depth is cm-noisy (HANDOFF). A truncation band smaller than the sensor noise cannot average samples; the TSDF turns into
  a cloud (also why EXTRACT_MIN_WEIGHT must reject single-view points). For a guidance/fallback TSDF use voxel >= 6 mm and trunc >= 30 mm (set via ScanParams.voxelFor / TRUNC_VOXELS per target). This reduces voxel count ~8x and makes live points less noisy. Risk: fallback mesh gets coarser (it is already poor).
- confidence(): returns null on size mismatch (E:1153) and the frame is integrated with conf = 1 silently (E:701); count it in diag (S).
- Final decision for the product owner: since ARCore depth is not in the final result, either (a) keep it purely as live feedback at 1/3 rate and coarse voxels, or (b) remove depth entirely and show coverage + photo quality only. (a) is the safe step.

====================================================================================================
## B. MEDIUM

### B1  Late stills for evicted/removed photos leak  (bug, S, risk none)
E:211 prune() removes `stills[worst.index]`, but a still for that index may not have arrived yet; resolveStills later does `stills[s.index] = StillRec(...)` (E:467) for a photo that no longer exists. File stays in cacheDir
until clearJpegs. Also stills in flight at stop() (up to 2 s) are never resolved (stillQueue is only drained in processFrame, E:677). Fix: remember evicted indices (Set) and delete on arrival; after stop() drain the queue once more with the last `seen` pose. 

### B2  takeStill return value ignored  (bug, S, risk none)
E:940 `taker(idx, e)` result dropped; if false (busy race, arActive false, camera closing, C:166-167) the photo is recorded without a still and nobody knows. Count `stillSkipped`; or defer lastPhoto/coverage.mark (E:924-925) until the request is accepted so the cell is not marked green for a photo that will have no still.

### B3  Coverage/lastPhoto marked before the photo exists  (bug, S, risk none)
E:924-925 mark coverage and lastPhoto before JPEG encode (E:948); if encode fails (E:953) the cell stays green and lastPhoto blocks retries within 3 cm / 5 deg. Mark on worker success (or un-mark).

### B4  lastThumb decoded for every photo but only shown on loss  (waste, S)
E:951 BitmapFactory.decodeFile per photo on the single worker (~10-20 ms, allocation) for a thumbnail that is shown only while lost (E:1074). Decode lazily on loss start or build it from the NV21 by subsampling.

### B5  Poses recomputed 4x per frame; JNI calls repeated  (waste, S)
`a.pose.inverse().compose(cam.pose)` at E:150, 571, 631, 669; `a.pose` read at 563, 571; `cam.pose`, `frame.imageMetadata` (651, 666, 930) repeatedly. Compute `rel`/`pose` once per camera frame and pass down.
Pose interpolation: poseAt (E:885) scans the 600-entry deque linearly per depth and per still; binary search or keep it (cheap). `selector.judge` is evaluated twice (E:692, E:697 via accept); fine but accept could take the verdict.

### B6  GL allocations every frame  (waste, S)
ScanGl.drawBox (ScanGl.kt:133-150) and drawDome (:156-175) allocate FloatArrays and two direct ByteBuffers (floats(), :195) per frame at 60 Hz; also glGet*Location each draw (:82-90, 180-183). Cache buffers (box/dome only change on scale / coverage change) and locations.

### B7  Dead / write-only code  (cleanup, S)
ScanShutter.next/lumaTarget/DEAD_EV/STEP_EV/GAIN (ScanShutter.kt:25-63) and ScanEngine.onLuma/meanLuma/lumaCount/lastLumaTs (E:429, 473-485, 541-542) are unused (onLuma is never set; only tests call `next`);
`lastObjLuma` (E:195, 939) is write-only; ScanGuide.maxOmega (:28), Coverage.counts (:77, 84), selectBalanced (:106-117, only Harness/tests); ScanParams.ROOM/GARDEN/of; ScanDiag.photoMsSum etc fine.
`ScanMeta.frames` (FrameRecord list, scan.json) is recorded for every depth frame but refine does not read it.

### B8  Photo/depth gating uses different blur units  (contradiction, S)
E:659 `fl/colorStep` => 2.0 px at ~480 px wide = 8 px at 1920; E:914 2.4*1.6 = 3.84 px at 1920 with translation. Depth selector ignores translation blur (E:659, 5-arg blurPx not used) although v0.63.1 showed that matters (ScanGuide.kt:20-26). Unify through one function and one unit (px at 1920).

### B9  ScanActivity/engine lifecycle  (bug, S)
A:215-217 onDestroy leaves engine.shutterInfo bound to the released camera; onCreate with kept engine does not reset `engine.session` anchor semantics (attachSession drops the anchor, E:88) which is right, but READY after save keeps boxBottom while anchor is null
(E:296, 417): `phase = READY` with boxBottom != null but anchor null -> start() allowed (E:309) and the live box is never drawn (E:559 needs anchor). Clear boxBottom when anchor is dropped. 

### B10  Gyro integration  (S)
E:129-140 `dt > 0.1` skips a whole step (sensor stalls produce under-count of turnDeg, shrinking the comparison); `acos(|q0|)` turnDeg is the total rotation, good, but bias is not removed (fine for < 5 s). Acceptable; just note for A2b.

====================================================================================================
## C. Thread-safety table (fields shared between GL thread / worker / main)
| field | writers | readers | verdict |
| seen (ArrayDeque) | GL; main in start() E:322 | GL | RACE (A8) |
| selector, coverage | worker E:317-318; GL via nothing | GL E:572, 692, 916; main push E:1071 | non-volatile swap (A8) |
| tsdf | worker | GL (volatile) | ok |
| photos, jpegs, photoCell, cellCount/cellWorst | worker | GL E:909, 917 (size, array reads), push E:1073 | benign tearing |
| stills (CHM), stillQueue (CLQ) | GL, worker (prune/clearJpegs) | refine on worker | ok; leak B1 |
| still counters (stillsNoPose...) | GL; worker clearJpegs E:501 | GL | benign |
| lastPhoto, photoCount | GL; main E:322 | GL | RACE at start (A8) |
| tableY | worker E:847; GL placeBox E:613 | main onScale E:304, worker | non-volatile, stale (A4) |
| boxBottom/boxSize | GL, main | GL, main | benign |
| anchor | GL placeBox, main attachSession/release | GL | acceptable (glView paused first) |
| verdict, tracking | GL | any thread via push | non-volatile, UI-only |
| diag counters | GL, worker, main(reset) | any | benign except reset race |
| ScanSharedCamera.busySinceMs/wantTs | GL, camera handler | both | volatile ok |

## D. Suggested order of work
1. A3 + A7 + A6 (S, no risk): fix diag, so the next real run can answer A1's "anchor or camera" question.
2. A1 step 0/1/2 + A4 (placement, stale tableY) + A8/A9.
3. A2 (segment at end of quarantine, Seen.segment) and segment-aware live TSDF (A1.4).
4. A5 + A10 (capture budget, cheaper live path); then reconsider A1.3 with the new diag.
