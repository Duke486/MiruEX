# Additional Permission under GNU GPL Version 3 Section 7 (Linking Exception)

As a special exception to the terms of the GNU General Public License version 3 (`LICENSE`), the copyright holders of the original source code of **MiruEX** grant you additional permission to combine, link, and distribute MiruEX's original source code with the **Meta Spatial SDK** (`com.meta.spatial:*`) and the **Meta Horizon OS** platform libraries required to build and run applications on Meta Quest devices, even though those platform SDK components are distributed under the Meta Platform Technologies SDK License Agreement rather than the GNU GPL.

## Scope & Important Notes

1. **Applies only to MiruEX original code**: This linking exception applies solely to original code authored for MiruEX. It does not modify or override the license terms of any third-party dependency.
2. **Third-party GPL dependencies**: Prebuilt APK artifacts that bundle third-party GPL-3.0 binaries (such as `org.jellyfin.media3:media3-ffmpeg-decoder`) remain subject to those upstream dependencies' own license terms. If you require a strictly copyleft-free binary build alongside proprietary platform SDKs, replace the GPL FFmpeg decoder dependency with a custom-built LGPL-2.1-only Media3 FFmpeg audio extension (without `--enable-gpl`) or standard Media3 decoders.
3. **Modified versions**: If you modify MiruEX, you may extend this exception to your version of the files, but you are not obligated to do so. If you do not wish to do so, delete this exception statement from your modified version.
