Comma tab-bar adaptation
Upstream: https://github.com/afk-surf/comma
Revision: e22113c75e1a36ad3906243365762a9570d7b132
License: GNU AGPL v3 (see LICENSE)

GlassBarOptics.java locally adapts the upstream TabBarLens optical parameters,
TabBarGeometry measures, ShellTabBar selection fade and in-place glyph zoom to
Ohide's existing FrameLayout. The packaged GlassLens optical shader is used
without local text replacement. This is not the complete upstream ShellTabBar:
router/menu, accessory, compact geometry and contextual menu are not ported.
The upstream reference files and our Java/smali changes accompany this build.
