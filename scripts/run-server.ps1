# 启动识别服务（默认 8000 端口）。密钥只从 server/.env 读取。
# 首次运行会自动创建 server/.venv 并安装依赖；没有 .env 时会先生成一份，填好后重新运行。
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$server = Join-Path $root 'server'
$py = Join-Path $server '.venv\Scripts\python.exe'

if (-not (Test-Path $py)) {
    Write-Host '首次运行：创建虚拟环境并安装依赖...'
    python -m venv (Join-Path $server '.venv')
    & $py -m pip install --disable-pip-version-check -r (Join-Path $server 'requirements.txt')
}
if (-not (Test-Path (Join-Path $server '.env'))) {
    Copy-Item (Join-Path $server '.env.example') (Join-Path $server '.env')
    Write-Host '已生成 server/.env。请填入 MODEL_BASE_URL / MODEL_NAME / MODEL_KEY 后重新运行本脚本。'
    exit 0
}
& $py -m uvicorn main:app --host 0.0.0.0 --port 8000 --app-dir $server
