# Dot-source in the API process only. Never execute .env as PowerShell.
$root = (Resolve-Path -LiteralPath "$PSScriptRoot/..").Path
$dotenv = Join-Path $root '.env'
$allowed = @('MODEL_KEY','AMAP_KEY','BRAVE_KEY','MODEL_NAME','MODEL_URL','WEATHER_ENABLED','MERCHANT_PAGES','BGE_DIR')
if (Test-Path -LiteralPath $dotenv) {
    foreach ($line in Get-Content -LiteralPath $dotenv -Encoding UTF8) {
        if ($line -cmatch '^\s*([A-Z_]+)\s*=\s*(.*?)\s*$' -and $allowed -ccontains $Matches[1]) {
            $key = $Matches[1]
            $value = $Matches[2].Trim('"').Trim("'")
            if ($value -and -not [Environment]::GetEnvironmentVariable($key)) {
                [Environment]::SetEnvironmentVariable($key, $value, 'Process')
            }
        }
    }
}
if ($env:MODEL_KEY -and -not $env:MODEL_URL) { $env:MODEL_URL = 'https://api.deepseek.com/chat/completions' }
if (-not $env:BGE_DIR -and (Test-Path -LiteralPath "$root/artifacts/bge/model_quantized.onnx")) {
    $env:BGE_DIR = Join-Path $root 'artifacts/bge'
}
