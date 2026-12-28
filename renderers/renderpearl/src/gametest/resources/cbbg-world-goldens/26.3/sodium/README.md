# Sodium 0.9.2 reference images

Sodium produces a different world image from vanilla even with CBBG disabled.
Tests select these images whenever Sodium is loaded, including as an Iris
dependency.

We repeated the [RGBA16F capture procedure](../README.md) with Sodium 0.9.2
at `c6833afc`. Two fresh OpenGL clients and two fresh Vulkan clients produced
identical source buffers and images. The GPU matched the CPU calculation
exactly. Each changed channel differed from the old RGBA32F reference by one
8-bit step. The original comparisons remain failed. We visually inspected
both modes and used their fixed-noise `scene-reference.png` files.

- Candidate SHA256: `1d0238b186367a808ba71eafdcabcaf4b65bf49d99743f8fcfc09a03556d5492`
- Capture driver SHA256: `033880c5c67dc46fd66bd3059f40f748a241fc17ab37f2089c027db50bef4bef`
- `enabled.png` SHA256: `12a023bbc824e2297976b9c46d52fc94e690c535e8b6237df11bdc97af7e6037`
- `demo.png` SHA256: `8b9be80db89d8da92e26f17cfc98da04139db34b56863bc9c9c88cd50b3a88a7`

Follow the parent README's update and capture-record requirements. Changes need
an explanation of the renderer or scene behavior and separate pixel validation.
Investigate a failing comparison before replacing its reference image.
