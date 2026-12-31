# Gateway image API key

Image Studio can connect directly to Windows Gateway using a dedicated API key. Phone pairing is not required for image rendering.

1. Generate a random key of at least 32 characters on the Windows PC. PowerShell can generate one with `[Convert]::ToHexString([System.Security.Cryptography.RandomNumberGenerator]::GetBytes(32))` on modern .NET.
2. Set `GATEWAY_IMAGE_API_KEY` in the environment of the Windows Gateway backend process to that key. Restart the Gateway so the backend inherits it. Keep the key private.
3. In the Android Gateway connection profile, enter the same key in the API key field. Select Gateway in Image Studio and refresh models. Enable Image Rendering on the PC if it is disabled.

Use HTTPS or a trusted encrypted tunnel for the connection. The key grants access to image operations and their saved jobs. It does not grant chat or engineering access. Rotate the key on both devices if it is exposed. Rotating it also changes the image job owner identity, so previously submitted jobs may no longer be accessible with the new key.
