param([Parameter(Mandatory)][string]$OutputFile)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing
$logo = [Drawing.Image]::FromFile((Resolve-Path (Join-Path $PSScriptRoot '../assets/gateway.png')))
$bitmap = [Drawing.Bitmap]::new(492, 942)
$graphics = [Drawing.Graphics]::FromImage($bitmap)
$bounds = [Drawing.Rectangle]::new(0, 0, $bitmap.Width, $bitmap.Height)
$gradient = [Drawing.Drawing2D.LinearGradientBrush]::new($bounds,
    [Drawing.ColorTranslator]::FromHtml('#040A0E'), [Drawing.ColorTranslator]::FromHtml('#102031'), [single]70)
$mint = [Drawing.ColorTranslator]::FromHtml('#8EE8DD')
$violet = [Drawing.ColorTranslator]::FromHtml('#ACAEF9')
$orbit = [Drawing.Pen]::new([Drawing.Color]::FromArgb(58, $mint), [single]2)
$light = [Drawing.SolidBrush]::new($mint)
$accent = [Drawing.SolidBrush]::new($violet)
try {
    $graphics.FillRectangle($gradient, $bounds)
    $graphics.InterpolationMode = [Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $graphics.SmoothingMode = [Drawing.Drawing2D.SmoothingMode]::AntiAlias
    $graphics.TranslateTransform(246, 471)
    $graphics.RotateTransform(-31)
    foreach ($radius in @(185, 216, 249, 288, 335, 390)) {
        $height = [int]($radius * 1.55)
        $graphics.DrawEllipse($orbit, -$radius, -$height, (2 * $radius), (2 * $height))
    }
    $graphics.FillEllipse($light, 209, -7, 14, 14)
    $graphics.FillEllipse($light, -5, -451, 10, 10)
    $graphics.FillEllipse($accent, -193, -8, 16, 16)
    $graphics.FillEllipse($accent, -7, 379, 14, 14)
    $graphics.ResetTransform()
    $graphics.DrawImage($logo, [Drawing.Rectangle]::new(114, 339, 264, 264))
    $bitmap.Save($OutputFile, [Drawing.Imaging.ImageFormat]::Png)
} finally {
    $accent.Dispose()
    $light.Dispose()
    $orbit.Dispose()
    $gradient.Dispose()
    $graphics.Dispose()
    $bitmap.Dispose()
    $logo.Dispose()
}
