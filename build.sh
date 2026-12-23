#!/usr/bin/env bash
# 生成 Cloudflare Pages 可部署的 dist 目录
# 只打包作品集与在线工具，避免把 Android 源码、node_modules、APK 等无关文件上传
set -e
cd "$(dirname "$0")"

rm -rf dist

# 作品集首页与素材
mkdir -p dist
cp index.html dist/index.html
cp -r assets dist/assets

# 自媒体平台物料
mkdir -p dist/assets/social
cp "三平台物料/B站.png" dist/assets/social/bili.png
cp "三平台物料/抖音.png" dist/assets/social/douyin.png
cp "三平台物料/小红书.jpg" dist/assets/social/xhs.png

# 在线网页工具
mkdir -p dist/tools/dsmm dist/tools/teleprompter dist/tools/best-worst dist/tools/waveform dist/tools/cover
cp "大声密谋/index.html" dist/tools/dsmm/index.html
cp "字幕机/口播字幕滚动.html" dist/tools/teleprompter/index.html
cp "best-worst/index.html" dist/tools/best-worst/index.html
cp -r "音频波形对比/dist/." dist/tools/waveform/
cp "封面设计/index.html" dist/tools/cover/index.html

echo "build done -> dist/"
