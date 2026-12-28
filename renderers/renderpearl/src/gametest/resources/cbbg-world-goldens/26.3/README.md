# 26.3 world reference images

The world tests switched to RGBA16F in `21a2b440`. The previous images still
used RGBA32F. With the same reference noise, each changed channel differed by
one 8-bit step, consistent with the lower precision of the stored input.

At `c6833afc`, the packaged `ReleaseWorldPixelsGameTest` captured a 960×540
scene at strength 2 on a GeForce RTX 3060 Ti with driver 620.85.02. Two fresh
clients per backend (OpenGL and Vulkan) produced identical RGBA16F buffers,
GPU screenshots and CPU images. The GPU matched the current-noise calculation
exactly. The four runs failed the old image check and remain failed.

After visual inspection, we used `scene-reference.png` from each mode.
[The Sodium captures](sodium/README.md) use the same procedure.

- Candidate SHA256: `1d0238b186367a808ba71eafdcabcaf4b65bf49d99743f8fcfc09a03556d5492`
- Capture driver SHA256: `033880c5c67dc46fd66bd3059f40f748a241fc17ab37f2089c027db50bef4bef`
- `enabled.png` SHA256: `6e9a56c8aba33aa83b5fe0db4825de92d1539836b46dd8506db642b7c25dd731`
- `demo.png` SHA256: `5b2fb8880d1ffd7a1327d270e2654e3df92f9fed9dfbd67992fd20cff0b381c1`

The scene check recomputes the captured float input with `reference-noise.png`,
the original generator's 16×16 tile from depth 8, seed 0, frame 0. It compares
that output exactly against these files, independently of the active noise
generator. GPU screenshots are checked separately against a CPU calculation
using the current noise, with a one-LSB allowance only at identified shader
rounding boundaries. Tests save both calculations as `scene-reference.png` and
`expected.png`.

- `reference-noise.png` SHA256: `1c161e20750ada795262618a2cc0d446de525a7c1ce8acd0dbf0a6efe9f9582c`

To update the images, inspect the scene, repeat the capture, check CPU/GPU results
and record the new capture details in a change for review. Tests must leave these
files unchanged. Investigate a failure before replacing a reference image.
Other Minecraft versions, optional renderers and hardware need their own tests.
