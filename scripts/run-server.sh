#!/usr/bin/env bash
# 启动识别服务（默认 8000 端口）。密钥只从 server/.env 读取。
# 首次运行会自动创建 server/.venv 并安装依赖；没有 .env 时会先生成一份，填好后重新运行。
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
server="$root/server"
py="$server/.venv/bin/python"

if [ ! -x "$py" ]; then
  echo "首次运行：创建虚拟环境并安装依赖..."
  python3 -m venv "$server/.venv"
  "$py" -m pip install --disable-pip-version-check -r "$server/requirements.txt"
fi
if [ ! -f "$server/.env" ]; then
  cp "$server/.env.example" "$server/.env"
  echo "已生成 server/.env。请填入 MODEL_BASE_URL / MODEL_NAME / MODEL_KEY 后重新运行本脚本。"
  exit 0
fi
exec "$py" -m uvicorn main:app --host 0.0.0.0 --port 8000 --app-dir "$server"
