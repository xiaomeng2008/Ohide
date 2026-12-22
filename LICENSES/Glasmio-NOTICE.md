# Glasmio optical shader adaptation

Upstream: https://github.com/NEORUAA/Glasmio
Revision: 45bb3f4341f396e47d7e9d99b2049964ce5caae7
License: Apache-2.0 (see LICENSE); underlying capture attribution retained in LICENSE-AndroidLiquidGlass.txt.

GlasmioOptics.java embeds the exact concatenated GlassRefractionShader from:
- glasmio-glass/.../render/effects/Lens.kt
- glasmio-glass/.../render/optics/GlassSdf.kt
- glasmio-glass/.../render/optics/NativeGlassRefraction.kt

extract.py reproduces the concatenation from upstream Kotlin const expressions.
GlasmioButtonMaterial.java is a local View/RenderNode adapter. It uses that SDF,
refraction and spectral shader, a same-window BackgroundView source and 5dp blur.
Face tint, border and press scheduling are local adapters, not a port of the full
Compose GlasmioButton / NativeGlassCompletion material pipeline. Upstream's
Compose ABI and API are not shipped. Existing button actions are retained.
