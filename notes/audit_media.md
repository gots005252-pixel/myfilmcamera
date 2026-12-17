# audit_media: 3D scan vs still/video capture code (read-only audit, v0.79.0)

Paths are relative to app/src/main/java/com/myfilmcamera/. Line numbers are from the working tree at HEAD b53272b.
Effort S/M/L. Risk = chance of regressing scan accuracy or photo/video quality.
Ranked by value (A = high, B = medium, C = cleanup).

Purpose recap: photo/video = pleasing tone (known sRGB ISP curve -> app tone curve, NR, sharpen). Scan = linear/consistent radiometry,
sharp geometry, texture colour that matches between views. Scan must NOT share tone/NR/sharpen, but SHOULD share sensor-level plumbing
(YUV read, JPEG write, metering, ISP config, timestamps, sharpness metric).

---------------------------------------------------------------------------------------------------
## A. High value

### A1  Scan still capture ignores the photo pipeline's "known ISP" config; uses HIGH_QUALITY NR+EDGE
- Category: contradiction / hurts geometry+colour
- File: scan3d/ScanSharedCamera.kt:180-181 (NOISE_REDUCTION_MODE_HIGH_QUALITY, EDGE_MODE_HIGH_QUALITY); no TONEMAP_* set anywhere in the file (grep: none); common() 151-156 only sets AF/stabilisation.
  Compare camera/IspConfig.kt:56-79 (applyTo: tonemap set to a KNOWN sRGB curve, NR = OFF/MINIMAL unless high ISO, EDGE = OFF) and camera/IspConfig.kt:96-107.
- What: the scan still asks the ISP for the strongest NR and edge enhancement, and leaves the tone map at the device default
  (TEMPLATE_STILL_CAPTURE = device "HQ" curve, not guaranteed sRGB). The photo path deliberately picks a known transfer so it can be linearised
  exactly (Transfer, IspConfig.transfer), and keeps NR/edge weak.
- Why it matters: EDGE HQ adds halos/overshoot at silhouettes (bias of the contour-based visual hull, the E/B metrics in HANDOFF); NR HQ smears
  low-contrast texture and SIFT/ZNCC response; unknown tone curve means the "ScanStillFix" log-linear colour LUT and ScanPhoto gains absorb a
  device-specific curve that differs between preview (ARCore TEMPLATE_RECORD, fast/auto curve) and still (HQ curve), which is one reason
  still colour needs a per-image fit (ScanStillFix.kt:12-18 comment).
- Fix: build the still request with IspConfig.from(characteristics).applyTo(b, highIso=false, still=true)-style call, but with a scan-specific
  override: NR = MINIMAL (or OFF if available), EDGE = OFF, TONEMAP = same known sRGB/gamma curve for BOTH the repeating ARCore request (createSession
  line 127-130) and the still request, so preview and still share one transfer. Expose a small `IspConfig.forScan()` (NR minimal, edge off, tonemap known).
  Keep CONTROL_AWB_LOCK / AE off for stills (see A2).
- Effort: S-M. Risk: medium (ARCore owns the repeating request on shared camera; tonemap on the repeating request may be overridden. Test first on the still request only, then measure A_med/B_med and dE in Harness/backtest).

### A2  AE/AWB drift between scan frames: preview AE+AWB auto, stills manual exposure but auto WB, no lock
- File: scan3d/ScanSharedCamera.kt:127-130 (repeating request: AE_MODE_ON, AWB default AUTO), :176 (still: AE_MODE_OFF but AWB untouched, so AWB auto), :151-156 common().
  Photo side: camera/CameraController.kt:650-657 (AE lock via aeLocked/aeLockUser, CONTROL_AWB_MODE chosen from s.wb.awbMode; no AWB lock either but WB is applied in app from a fixed setting).
- What: every scan frame gets its own auto white balance and (preview) auto exposure. The still gets manual exposure = f(object luma) per shot
  (ScanStill.exposure, ScanShutter.kt:75-81), so brightness changes shot to shot by design (ratio 0.25..16, i.e. -2..+4 EV, RATIO_MAX at :72), and colour
  shifts via AWB. Everything is then repaired after the fact by ScanPhoto.gains (brightness only, 20 pair minimum, ScanPhoto.kt:56-66) and
  ScanStillFix LUTs.
- Why it matters: colour/texture mismatch between views, per-photo seams, the "backtest dE worse" note in HANDOFF (Unresolved: colour). Radiometric
  consistency is cheaper to get at capture than to fix in post.
- Fix: (1) set CONTROL_AWB_LOCK=true (or AWB_MODE_OFF with COLOR_CORRECTION_GAINS captured from the first good preview result) on the still request and,
  where ARCore allows, on the repeating request after the first N frames; (2) choose the still exposure ONCE per scan (or per large view change) rather
  than per shot, then only change it when yHi would clip; record the exposure in each Still (already: Still.exposureS/iso) so ScanPhoto can compensate
  exactly (gain = E_ref/E_i in linear) instead of estimating from feature colours. This turns ScanPhoto.gains into a refinement, not the primary fix.
- Effort: M. Risk: medium (ARCore may reject changes on the repeating request; per-scan fixed exposure may clip with strong light gradients, so keep the yHi guard).

### A3  Metering is implemented three times, with three different conventions (gamma 2.2 vs sRGB, 8-bit Y vs linear EV, mean vs median vs 90th pct)
- Files: scan3d/ScanShutter.kt:58-63 (next(): Y treated as gamma 2.2), :75-81 (exposure(): pow(...,2.2)), :87-103 boxHighLuma (90% histogram), :109-126 objectLuma (median histogram);
  scan3d/ScanEngine.kt:477-486 meanLuma (16 px subsample);
  camera/CameraController.kt:520-545 exposureError + onMeter (mean log-raw EV and highlight EV from the GL renderer, render/PreviewRenderer.kt metering), tone/Transfer.kt (exact sRGB/GAMMA_22 decode).
- What: scan converts 8-bit Y to "linear ratio" with a pure 2.2 power; photo path decodes with the real transfer function (IspConfig.transfer / Transfer.decode) and meters in log-linear EV with highlight protection (exposureError: hi-limit + max-protect).
  The scan version has the same idea (target mean + highlight cap = ScanStill.exposure's yHi term) but re-derived ad hoc.
- Why it matters: if A1 sets a known sRGB tone map, 2.2 vs sRGB piecewise differs by ~1/3 EV in the shadows (where black speakers live), which is where scan exposure is chosen. Two sets of constants (HI_LUMA 225, TARGET_LUMA 100 vs HI_LIMIT_EV, HEADROOM_EV) that should agree on "what is clipped".
- Fix: put a pure function `CaptureMeter.exposureForRoi(y: ByteArray, w,h, roiRect, transfer): Meter(meanEv, hiEv, median, p90, clipFrac)` in a shared object, using Transfer.decode. Photo's exposureError(target, mean, hi) logic becomes `CaptureMeter.exposureErrorEv`; scan calls it with the object ROI (box projection stays scan-specific: the 8-corner projection in boxHighLuma/objectLuma duplicates itself, see C1).
- Effort: M. Risk: low-medium (keep outputs within 0.1 EV in a unit test comparing old/new on saved luma arrays).

### A4  Dead / duplicated exposure-control code in ScanShutter (v0.73 repeating-request path)
- File: scan3d/ScanShutter.kt:36-38 isoCap, :51-52 lumaTarget, :54-63 next(), constants LUMA_MIN/MAX/STEP_EV/GAIN/DEAD_EV (:25-32), ISO_GAIN_MAX; scan3d/ScanEngine.kt:429 onLuma, :477-486 meanLuma, :541 call site; ScanActivity.kt:215 (sets onLuma=null).
- What: grep shows isoCap/lumaTarget/next/ISO_GAIN_MAX have NO callers outside ScanShutter itself; engine.onLuma is never assigned a non-null callback (only nulled). ScanSharedCamera.kt:26-30 comment says setRepeatingRequest must not be called any more. So the v0.73 closed-loop AE (mean luma -> next exposure) is dead, and `meanLuma` runs a CPU image acquire every 6th frame only if onLuma != null (so never).
- Fix: delete ScanShutter.next/lumaTarget/isoCap/LUMA_*/STEP_EV/GAIN/DEAD_EV, ScanEngine.onLuma/meanLuma/lastLumaTs/lumaCount. Keep split() (still path) and TARGET_S/MIN_S/MAX_S.
- Effort: S. Risk: very low (compile will prove it).

### A5  "shutter still taken 0" while stills exist: counters live on the camera instance, engine/diag outlive it
- File: scan3d/ScanSharedCamera.kt:76-80 summary() (counters stillsTaken/Saved/Failed are instance fields, :44-46 area, incremented at :199 (taken), pair() (saved), onCaptureFailed); scan3d/ScanActivity.kt:177-179 (new ScanSharedCamera, then engine.shutterInfo = c::summary), :239 (non-fast branch sets shutterInfo to "auto (ARCore)"), fallBack()/toggleShutter() -> recreate() (:262-283), onDestroy :213-218 (camera=null, camera.release());
  scan3d/ScanEngine.kt:1017 (`diag.shutter = shutterInfo()` evaluated in store(), i.e. at SAVE time) and :868 (refine log, evaluated at refine time); stills map and jpegs are on the ENGINE (kept across Activity recreation: `kept`, ScanActivity onDestroy).
- Diagnosis (inferred from code, not reproduced): "taken N saved M" cannot show taken 0 with saved>0 on one ScanSharedCamera instance
  (saved requires a take). The only way to see taken 0 and still find stills in the engine is a DIFFERENT camera instance: any recreate() (fallBack tier change, toggleShutter, a configuration change not in android:configChanges such as uiMode/density/locale/fontScale, which AndroidManifest.xml:74 does not list)
  creates a new ScanSharedCamera with counters at 0 and re-points engine.shutterInfo to it, while the engine (and its stills/jpegs from the earlier instance) is kept. Also, when the tier fell back to "none" (maxStillW == 0) summary() returns "still none" and stillTaker is null, so useStill (ScanEngine.kt:741) is false even though stills/ files exist from before.
  A second contributor: stillsTaken++ happens inside handler.post AFTER s.capture() (ScanSharedCamera.kt:199), whereas the ARCore frame thread reads it at :1017 without ordering; harmless but can lag by one.
- Why it matters: the diag line is the main evidence when a scan goes wrong; it is currently misleading.
- Fix: move the counters (taken/saved/failed/noPose/old/gap + last plan + still size/tier) into ScanDiag (owned by the engine, survives camera recreation) and have ScanSharedCamera report events (onTaken/onSaved/onFailed). Snapshot `diag.shutter` when REFINE starts as well as at store(). Add the tier (STILL_TIERS) and session generation counter to the line (e.g. "cam#2").
  Quick verification without code change: in diag.txt compare "stills used/not used withStill/all0" (ScanEngine.kt:868) with "shutter ..." line; if withStill>0 and taken==0, it is the instance reset.
- Effort: S. Risk: very low.

---------------------------------------------------------------------------------------------------
## B. Medium value

### B1  Two YUV->NV21 copies, two NV21->RGB, two NV21->JPEG, and a third reader in photo path
- Files: scan3d/ScanEngine.kt:1163-1180 `nv21(img)` (internal, companion); scan3d/ScanSharedCamera.kt:206-220 `toJpeg` (private; the Y/UV copy loop is a verbatim duplicate of nv21 including the V/U interleave);
  process/YuvToneProcessor.kt:74-86 YuvFrame.copyOf (raw plane bytes + strides, no NV21); camera/RawProbe.kt:135 (Y-only read).
  NV21->RGB: scan3d/ScanEngine.kt:1182-1197 nv21ToRgb (BT.601 LIMITED range: yy-16, 1.164, 1.596...); process/YuvToneProcessor.kt:128-142 (FULL-range JFIF 1.402/0.344/0.714/1.772, with chroma bilinear upsampling).
  JPEG: ScanEngine.kt:948 and ScanSharedCamera.kt:216 both YuvImage.compressToJpeg(..., 92) (full-range JFIF); photo path writes Bitmap JPEG at 95 (save/PhotoSaver.kt:41).
- Contradiction (correctness): nv21ToRgb assumes limited range, but the JPEG that is written from the same NV21 (YuvImage) and later decoded by BitmapFactory in refine is full-range. So TSDF colour (live) and refine/texture colour (decoded JPEG) use different Y->RGB mappings: blacks lifted/whites clipped differently (limited-range expansion of 16..235 vs none). ScanStillFix/ScanPhoto then "correct" this mismatch statistically.
  Which is right depends on the camera: Android YUV_420_888 from camera2 is full-range JFIF for ARCore's CPU image on Pixel in practice (YuvImage assumes the same), so nv21ToRgb is probably the odd one out. Verify by decoding one NV21 both ways against the JPEG.
- Fix: one `ImageOps` file: `copyYuv420ToNv21(img)`, `yPlaneOf(img)`, `nv21ToRgb(nv, w, h, step, fullRange=true)`, `nv21ToJpeg(nv, w, h, q, out)`. YuvToneProcessor.YuvFrame stays (photo needs strides and bilinear chroma) but can build from the same plane-copy helper. Photo's chroma upsampling is better (bilinear); scan's nearest 2x2 is fine for geometry but the shared helper could offer both.
- Effort: S-M. Risk: low for the copy; medium for the range change (changes TSDF colours; check A/B).

### B2  Blur/motion estimate: scan uses gyro+speed model only; photo pipeline already has a measured sharpness tool (EdgeMtf) and gyro blur logic
- Files: scan3d/ScanGuide.kt:20-29 blurPx (omega*exposure*focal; the 5-arg variant adds translation speed/distance); scan3d/ScanEngine.kt:659 (blur with exposureS from frame.imageMetadata, NOT the still's), :912 (maybePhoto gate: blur <= PHOTO_BLUR_MAX_PX*1.6 for stills, STILL_BLUR_RELAX :194).
  Photo side: process/EdgeMtf.kt:25-220 (slanted-edge MTF; Result.at(f); fitGain), process/Sharpen.kt, render/GyroRate.kt, record/GyroLogger.kt (gyro + rolling shutter time).
- What: the gate predicts blur for the PREVIEW exposure (e.g. 1/60) but the still is taken a moment later at 1/250 with a different motion; the actual still's blur is never measured. In refine, picking among up to 90 photos ignores real sharpness (ScanGuide.selectBalanced sorts by predicted blur, ScanGuide.kt:~110; but v0.76.8 switched to even index spacing, so blur is not used for choice at all).
- Fix: (1) a cheap per-photo sharpness score `ImageOps.sharpness(y, w, h)` (variance of Laplacian or the gradient-energy ratio at two scales; EdgeMtf is a calibration chart tool and needs a slanted edge so it cannot be reused directly, but its edge-spread/gradient code (EdgeMtf.esf/mtfOf) can be generalised to "10-90% rise distance" on the object silhouette which scan already has from ScanSil). Score each still in onStill and in the preview jpeg thread; use it to pick the best photo per cell and to drop the blurriest 10-20% before BA. (2) compute the blur prediction with the ACTUAL still exposure (Still.exposureS is known after capture; ScanShutter.split plan known before) rather than the preview's.
- Effort: M. Risk: low (additive, used for ranking).

### B3  Still ISO/exposure caps contradict each other; ISO can exceed STILL_ISO_MAX (up to the 7276 seen)
- File: scan3d/ScanSharedCamera.kt:168 `cap = min(STILL_ISO_MAX=3200, isoMax)`, :258 STILL_ISO_MAX; scan3d/ScanShutter.kt:41-48 split(): line 46 `if (iso * t < e) iso = min(e / t, isoMax)` raises ISO beyond `cap` up to the device isoMax whenever even the slowest shutter (MAX_S = 1/30, :20) cannot reach e. ScanStill.exposure lets e grow by up to RATIO_MAX = 16x (+4 EV, ScanShutter.kt:72), so in dim rooms e/(1/30) exceeds 3200 and ISO goes to the device max.
  Photo side: camera/CameraController.kt isoCap(s) / programLine (~600-630) caps auto ISO by setting and falls back to longer shutter up to maxAutoShutterNs and then residual gain; ISO range from characteristics (isoRange at :294).
- What: comment at STILL_ISO_MAX says "beyond this, slow the shutter", but the code does that only up to 1/30 s, then breaks the cap. The same photo pipeline has an explicit NR curve for ISO >= 200-400 (NoiseReduction.ISO_START/FULL) because high ISO needs it; scan removes ISP NR (A1 aside) and nothing replaces it, so ISO 7276 stills carry heavy chroma noise into SIFT/ZNCC and colour.
- Fix: decide a policy: stills should never exceed ISO cap; instead accept longer shutter up to a blur-based limit (1/60..1/30) and, failing that, skip the still (preview frame stands in; ScanStillFix already handles "no still"). Alternatively let ISP NR = FAST/HQ ONLY when iso > cap (what IspConfig.applyTo(highIso) does). Log the achieved (t, iso) per still in diag (min/max histogram).
- Effort: S. Risk: low-medium (fewer stills in dim light).

### B4  Resolution/size mismatch and size selection duplicated
- Files: scan3d/ScanSharedCamera.kt:92-95 (YUV 16:9, width <= STILL_TIERS 4096 => 3840x2160; fallback tiers 1920, 0 in ScanActivity.kt:475); scan3d/ScanEngine.kt:1114-1127 pickConfig (CPU image <= 1920x1080 for ARCore); camera/CameraController.kt:264-285 (photoPreviewSize 4:3 <= 1920x1440, eisPreviewSize 16:9 <= 1920x1080, standardCaptureSize largest 4:3 YUV, highResCaptureSize), :340-344.
- What: scan previews at 1920x1080 (16:9, ARCore config) and stills at 3840x2160 16:9; photo mode uses 4:3 (4:3 uses the full sensor area; 16:9 crops the sensor vertically). Both share the same lens so intrinsics scale differently: the scan's still has a different FOV from the 4:3 photo mode and the intrinsics (ba.fx..) are scaled between preview and still with a pure scale (ScanEngine.kt:832 `s2`), which is only valid if both are crops/scales of the same active-array region with the same aspect.
  Same selection logic (filter by aspect ratio, <= max width, maxBy area) is written three times.
- Fix: one `CaptureSizes.largest(map, format, aspect, maxW)` helper (photo + scan). Verify that ARCore's 1920x1080 and the 3840x2160 still come from the same crop of the active array (check SCALER_CROP_REGION from TotalCaptureResult on both); if not, scale as crop+scale not scale only. 3840x2160 never arrives at refine in full anyway: readPx decodes with inSampleSize (ScanEngine.kt:808-816) down to ~960/1280 px wide, so 4K only costs capture time (YUV copy + JPEG ~100 ms+) and memory. Consider tier 1920x1080 stills by default and 4K only when object is small in frame.
- Effort: S (helper) / M (verify crop). Risk: low.

### B5  Timestamp handling: three separate mechanisms, still ts compared against ARCore frame ts with an ad-hoc offset
- Files: scan3d/ScanSharedCamera.kt:189 (res SENSOR_TIMESTAMP), :246 (wantTs matched to Image.timestamp, with wantTs set in onCaptureStarted :175-178 and read on the reader thread: race if the image arrives before onCaptureStarted; both run on `handler` so they are serialised, but the ImageReader listener also uses `handler`, so ordering relies on the camera HAL delivering started before buffer, fine on Pixel but not guaranteed);
  scan3d/ScanEngine.kt:236-237 Seen.camTs vs ts, :445-470 resolveStills/poseAt with STILL_MAX_GAP_NS 1.5 s and STILL_EDGE_NS 60 ms, diag stillTsNote; record/GyroLogger.kt and camera/CameraController.kt:697-701 (onSensorResult passes SENSOR_TIMESTAMP; rolling shutter in rollingShutterNs :~710) use sensor timestamps with the gyro on the same timebase.
- What: scan interpolates the ARCore pose to the still's exposure START timestamp, not the exposure MID-point, and ignores rolling shutter readout skew (rollingShutterNs is already computed in photo path). At 1/250 s the offset is only 2 ms, but readout (~10-15 ms at 4K) matters: pose error = angular rate x skew; at 60 deg/s that is 0.6-0.9 deg, i.e. the 3-10 degree preview/still pose mismatch noted in ScanStillFix.kt:10-12 is mostly pose-interp + AR pose lag, which ScanStillFix then solves per image by PnP (expensive: SIFT on the still + RANSAC).
- Fix: use `ts + exposure/2 + readout/2` as the sample time when interpolating (the photo path's rollingShutterNs and GyroRate can supply the readout term); share one `SensorClock` helper (sensor ts <-> ARCore ts offset estimate) between GyroLogger, recording and scan.
- Effort: M. Risk: low (tiny shift; evaluate by `inliers` and reprojection of ScanStillFix).

### B6  Lens distortion / intrinsics: scan fits k1,k2 + fx per scan; photo path already knows the ISP distortion state and shading
- Files: scan3d/ScanBA.kt:129-140 (undistort, k1 k2 in BA), scan3d/ScanRefine.kt:92-100 (undistortImg), scan3d/ScanEngine.kt:652-657 (ARCore imageIntrinsics/textureIntrinsics), :832 (ba.* scaled to refine width);
  camera/CameraController.kt:196-197 (DISTORTION_CORRECTION_MODE reported as "off"/"isp"), :159-176 STATISTICS_LENS_SHADING_MAP (ShadingMap.kt) used for vignette correction on photos.
- What: scan never records whether the still was lens-distortion corrected by ISP (DISTORTION_CORRECTION_MODE default FAST on Pixel for the still template, possibly OFF for ARCore's repeating TEMPLATE_RECORD), and it does not read LENS_SHADING (vignette) at all. A distortion-corrected still versus an uncorrected preview would have different k1/k2 but the code gives both the same BA k (ScanStillFix.fix takes one `k`, :44-45). Vignetting is a radiometric inconsistency across the image that adds a view-dependent colour term in the texture (ScanTexture gains are per chart only, ScanTexture.kt:175-199, bound to 0.6..1.6).
- Fix: (1) in createSession and takeStill set DISTORTION_CORRECTION_MODE to the SAME explicit value (OFF) for preview and still, and log the result's mode into diag (photo code already has the reader at CameraController.kt:196). (2) pass the lens shading map (ShadingMap) through to ScanPhoto/ScanTexture as a per-photo radial gain (photo pipeline already has ShadingMap.kt, 46 lines, reusable as-is) - or just ensure the ISP applies it (LENS_SHADING_MODE_HIGH_QUALITY, default usually on).
- Effort: S for (1), M for (2). Risk: low.

---------------------------------------------------------------------------------------------------
## C. Cleanup / smaller

### C1  objectLuma and boxHighLuma duplicate the box-projection and histogram loops (ScanShutter.kt:87-126)
Identical 8-corner projection + bbox + 4-px-step histogram, differing only in ROI (full bbox vs centre half) and percentile (90% vs 50%). Merge into `boxRoiHistogram(...)` returning the 256-bin histogram once; both stats read from it (also saves a second pass over the Y plane, done twice per photo at ScanEngine.kt:936-937). Effort S, risk none.

### C2  Y8 -> FloatArray gray copy (scan) vs Y plane read (photo)
scan3d/ScanEngine.kt:1153-1160 (the block before nv21): converts a plane to FloatArray/255 per pixel with pixelStride loops; same plane-reading pattern as RawProbe.kt:135 and YuvToneProcessor.YuvFrame. Fold into the ImageOps `yPlane` helper. Effort S.

### C3  JPEG decode paths: BitmapFactory.decodeFile with inSampleSize x4 (readPx, ScanEngine.kt:808-812 and :769; thumbnail :951; ScanLibrary.kt:75)
Each re-decodes the full JPEG: refine decodes every photo at least twice (features at full size :769, then undistort at sampled size :816/:854), and stills with a second readPx (:822). Use one decode per photo at the working size with `BitmapFactory.Options.inSampleSize`, and ignore EXIF (scan JPEGs have none; photo saver writes EXIF orientation, so do not mix). Effort M, saves a good part of the 150-400 s finishing time. Risk low.

### C4  Noise reduction: scan has none after dropping ISP NR (A1); photo NR is shader+CPU and profile-based
process/NoiseReduction.kt (wavelet, noise measured per brightness bin, ISO-scaled, GRAIN put back) is intentionally cosmetic. For scan, a MINIMAL variant is useful only for high-ISO stills: reuse `NoiseReduction.estimate...profile` for the MEASUREMENT of sigma (noise level per bin), and use that sigma (a) to weight ZNCC/SIFT and (b) to decide whether a still is too noisy to use (replaces the ISO cap hack in B3). Do NOT reuse the denoise itself on the scan path (it re-grains and re-boosts). Effort M, risk low.

### C5  Colour model mismatch: scan does log-ratio gains in gamma-encoded 8-bit (ScanPhoto.kt:57-66 ln(ca/cb) on encoded values; ScanStillFix log-linear LUT); photo path linearises with Transfer
Gains computed on encoded values are valid only for a pure power law; with the 2.2-vs-sRGB difference near black, shadows get a different gain than highlights, which ScanStillFix patches with a per-image curve (this is partly why the LUT is needed). Moving ScanPhoto to linear light (decode with Transfer, apply gain, re-encode) makes gain = exposure ratio physically correct and removes the need for a curve in most cases. Effort M, risk medium (A/B on dE backtest).

### C6  Photo path: nothing to import back, but two stale things worth noting
- CameraController keeps OIS ON always (line 679) and EIS for video; scan turns both OFF (ScanSharedCamera.kt:154-155, correct for geometry: OIS shifts the principal point per frame, which BA assumes constant). Keep scan separate.
- Scan requests CONTINUOUS_PICTURE AF (ScanSharedCamera.kt:153) so focus breathing changes focal length by up to a few per mille between frames, and BA fixes fx (one value). Photo code has AF-region/hold logic (CameraController.kt afHeld/aeLocked/unlockAfAe, :467 :773-789) that could LOCK focus after the first sharp frame during a scan (LENS_FOCUS_DISTANCE is already read in Still.focusDiopter, ScanSharedCamera.kt:43). Effort S-M, medium value for 3 mm accuracy.

---------------------------------------------------------------------------------------------------
## D. Proposal: shared `ImageOps` / `CaptureMeter` module

New package `com.myfilmcamera.imaging` (pure Kotlin where possible, no ARCore import):

| Function | Moves from | Used by |
|---|---|---|
| `Yuv.copyToNv21(Image)`, `Yuv.yPlane(Image)` | ScanEngine.nv21 (:1163), ScanSharedCamera.toJpeg copy loop (:206-220), ScanEngine gray copy (:1153) | scan, photo (YuvFrame.copyOf builds on it), RawProbe |
| `Yuv.nv21ToRgb(nv,w,h,step, fullRange)` | ScanEngine.nv21ToRgb (:1182) | scan TSDF; reconcile with YuvToneProcessor matrix constants (shared constants only; photo keeps its tone mapping) |
| `Yuv.nv21ToJpeg(nv,w,h,q)` | ScanEngine:948, ScanSharedCamera:216 | scan (both) |
| `CaptureMeter.roiStats(y,w,h,roi,transfer)` -> mean/median/p90/clipFrac (log EV) | ScanStill.objectLuma/boxHighLuma (C1), meanLuma (A4: delete), CameraController.exposureError inputs | scan stills, photo spot/evaluative metering |
| `CaptureMeter.exposureErrorEv(target, mean, hi)` | CameraController.exposureError (:~540) | photo AE loop and ScanStill.exposure |
| `Sensor.splitExposure(e, caps...)` | ScanShutter.split + CameraController.programLine | scan stills (fixed 1/250 target), photo P-mode program line (different targets, same arithmetic) |
| `Sharpness.score(y,w,h)` / `Sharpness.edgeRise(...)` | new, built from EdgeMtf.esf helpers | scan photo ranking (B2); photo could use it for focus-peaking/AF confidence |
| `CaptureSizes.largest(map, fmt, aspect, maxW)` | CameraController :264-285, ScanSharedCamera :92, ScanEngine.pickConfig | all |
| `SensorClock` (sensor ts <-> ARCore ts, exposure mid-point, rolling shutter) | ScanEngine.poseAt/resolveStills + GyroLogger/CameraController | scan, video gyro |
| `IspConfig.forScan()` | new, next to IspConfig.applyTo | scan (NR minimal/off, edge off, known tonemap, AWB lock, distortion mode explicit) |

STAYS SEPARATE (scan-specific, must not be shared with photo/video):
- The tone pipeline: ToneCurve, SceneWindow, Sharpen, NoiseReduction (denoise + GRAIN), YuvToneProcessor.mapPixel, film shaders. Scan wants linear/known transfer, no local contrast, no grain.
- OIS/EIS choice (scan OFF, photo ON/PREVIEW), AF policy (scan: lock after first sharp frame; photo: continuous/region), exposure policy (scan: object-ROI + fixed per scan + 1/250 target and blur gate; photo: user EV and program line + highlight headroom), frame rate/duration (scan: >= 33.3 ms, same as photo stills).
- Photometric consistency (ScanPhoto gains, ScanStillFix LUTs, ScanTexture charts) stay in scan; they consume the exposure/ISO metadata that capture now records exactly.
- Box projection (ScanStill.objectLuma ROI), TSDF colour sampling, step/decimation rules (colorStep).

### Suggested order (value/effort)
1. A4 delete dead code (S), A5 counters into ScanDiag (S) - makes next device test trustworthy.
2. A1+A2 (IspConfig.forScan, AWB lock, per-scan exposure) behind a feature flag; test on device with the same speaker; compare A/B/E/H and dE with Harness backtest.
3. B1 shared Yuv helpers (+ confirm limited vs full range), C1, B3 ISO policy.
4. B2 sharpness score, B5 mid-exposure timestamps, B6 distortion mode explicit.
5. A3/C5 shared meter and linear-light gains once A1 fixes the transfer.

### Needs on-device test (stop and ask user)
- A1/A2: still with NR MINIMAL + EDGE OFF + AWB lock; compare B_med/E bias and dE.
- B1: save one NV21 and compare limited vs full range reconstruction against the saved JPEG.
- A5: confirm the diag line behaviour by toggling shutter mode (recreate) mid-scan.
