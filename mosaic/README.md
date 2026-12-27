# Mosaic sources

`quickcam_policy.calima` is the maintained capture-policy source. `quickcam_policy.hlir` is its checked Tessera HLIR derivative. `HostedPolicy.py` calls the native policy build; the Android app checks the corresponding pure Java decisions in `app/src/main/java/com/mosaic/quickcam/core`.

The policy has no camera or storage access. To run the cross-backend check, supply a local Mosaic Compiler checkout to `verify_policy.py` with `--compiler-root` and choose an output directory with `--output-dir`. The Android app can be built without that compiler checkout.
