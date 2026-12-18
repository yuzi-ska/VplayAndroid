#!/usr/bin/env python3
"""最小 Emby 兼容服务，用于 Vplay 的 401 / HLS / 弱网回归。

生成物（HLS 分片、mode.txt、日志）默认放在仓库的 build/fake-emby/ 下，
不进版本库；也可以用 --assets 指定任意目录。

模式（assets 目录下的 mode.txt，或 --mode 参数）：
  b  正常：Views / Items / PlaybackInfo / m3u8 / ts 全 200
  a  401：登录成功，之后所有已认证请求返回 401（验证会话失效踢线）
  j  抖动：在 b 的基础上，/hls/* 请求随机延迟 0-800ms，并按概率 503 或提前断连（弱网模拟）

用法：
  python scripts/fake-emby/server.py --port 18096 --mode b
  echo j > build/fake-emby/mode.txt     # 运行中切模式，无需重启
"""

import argparse
import json
import os
import random
import shutil
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse

TOKEN = 'faketoken'
USER_ID = 'fakeuser1'
ITEM_ID = 'fakeitem1'
SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
REPO_ROOT = os.path.abspath(os.path.join(SCRIPT_DIR, '..', '..'))
DEFAULT_ASSETS = os.path.join(REPO_ROOT, 'build', 'fake-emby')

ASSETS_DIR = DEFAULT_ASSETS
MODE_FILE = os.path.join(ASSETS_DIR, 'mode.txt')

# 时长仅用于让播放器拿到合理的 RunTimeTicks；实际由 m3u8 决定。
ITEM_TICKS = 400_000_000

ITEM = {
    'Id': ITEM_ID,
    'Name': 'HLS 假源测试片',
    'Type': 'Movie',
    'MediaType': 'Video',
    'RunTimeTicks': ITEM_TICKS,
    'ProductionYear': 2026,
    'Overview': '本机假 Emby 提供的 HLS 测试片（H.264，无需编码器切片生成）',
    'UserData': {'PlaybackPositionTicks': 0, 'PlayCount': 0, 'IsFavorite': False, 'Played': False},
}
VIEW = {'Id': 'lib1', 'Name': '测试库', 'CollectionType': 'movies', 'Type': 'CollectionFolder'}


def current_mode(default='b'):
    try:
        with open(MODE_FILE, 'r', encoding='utf-8') as f:
            mode = f.read().strip()
        return mode if mode in ('a', 'b', 'j') else default
    except OSError:
        return default


def send_json(handler, code, obj):
    body = json.dumps(obj).encode('utf-8')
    handler.send_response(code)
    handler.send_header('Content-Type', 'application/json; charset=utf-8')
    handler.send_header('Content-Length', str(len(body)))
    handler.end_headers()
    handler.wfile.write(body)


class Handler(BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'

    def log_message(self, fmt, *args):
        # 只把请求行写进 stderr，便于回归时核对 App 实际请求了哪些地址
        sys.stderr.write('%s %s\n' % (self.command, self.path))
        sys.stderr.flush()

    def do_GET(self):
        self._route()

    def do_POST(self):
        self._route()

    def do_DELETE(self):
        self._route()

    def _route(self):
        path = urlparse(self.path).path
        low = path.lower()
        length = int(self.headers.get('Content-Length') or 0)
        if length:
            self.rfile.read(length)

        if low.endswith('/users/authenticatebyname'):
            return send_json(self, 200, {
                'AccessToken': TOKEN,
                'User': {'Id': USER_ID, 'Name': 'fake'},
            })
        if low.endswith('/system/info/public'):
            return send_json(self, 200, {'Id': 'fake-emby', 'ServerName': 'FakeEmby', 'Version': '4.8.0'})

        mode = current_mode()
        if mode == 'a':
            return send_json(self, 401, {'error': 'Unauthorized'})

        if low.startswith('/hls/'):
            if mode == 'j':
                time.sleep(random.uniform(0.0, 0.8))
                roll = random.random()
                if roll < 0.25:
                    return send_json(self, 503, {'error': 'Service Unavailable'})
                if roll < 0.35:
                    # 提前断连：声明完整长度但只写一部分，让播放器看到连接中断
                    self.send_response(200)
                    if low.endswith('.m3u8'):
                        self.send_header('Content-Type', 'application/vnd.apple.mpegurl')
                    else:
                        self.send_header('Content-Type', 'video/mp2t')
                    self.send_header('Content-Length', '10485760')
                    self.end_headers()
                    self.wfile.write(b'\x00' * 1024)
                    self.close_connection = True
                    return
            return self._send_hls(path, low)

        if low.endswith('/system/info'):
            port = self.server.server_address[1]
            return send_json(self, 200, {'Id': 'fake-emby', 'LocalAddress': 'http://127.0.0.1:%d' % port})
        if low.endswith('/views'):
            return send_json(self, 200, {'Items': [VIEW], 'TotalRecordCount': 1})
        if low.endswith('/items/latest') or low.endswith('/items/resume'):
            return send_json(self, 200, {'Items': [], 'TotalRecordCount': 0})
        if low.endswith('/playbackinfo'):
            port = self.server.server_address[1]
            return send_json(self, 200, {
                'PlaySessionId': 'ps1',
                'MediaSources': [{
                    'Id': 'ms1', 'Name': 'hls', 'Container': 'hls', 'Protocol': 'Http',
                    'SupportsDirectPlay': True, 'SupportsDirectStream': True, 'SupportsTranscoding': False,
                    'DirectStreamUrl': 'http://127.0.0.1:%d/hls/video.m3u8' % port,
                    'RunTimeTicks': ITEM_TICKS,
                    'MediaStreams': [{'Type': 'Video', 'Codec': 'h264', 'Width': 1080, 'Height': 2400, 'Index': 0}],
                }],
            })
        if '/images/' in low:
            return send_json(self, 404, {})
        if '/items/' in low:
            if path.rsplit('/', 1)[-1].lower() == ITEM_ID:
                return send_json(self, 200, ITEM)
            return send_json(self, 200, {'Items': [], 'TotalRecordCount': 0})
        if low.endswith('/items'):
            return send_json(self, 200, {'Items': [ITEM], 'TotalRecordCount': 1})
        return send_json(self, 200, {'Items': [], 'TotalRecordCount': 0})

    def _send_hls(self, path, low):
        name = 'video.m3u8' if low.endswith('.m3u8') else os.path.basename(path)
        assets = os.path.realpath(ASSETS_DIR)
        target = os.path.realpath(os.path.join(assets, name))
        try:
            inside = os.path.commonpath([assets, target]) == assets
        except ValueError:  # Windows 上不同盘符没有公共前缀
            inside = False
        if not inside or not os.path.isfile(target):
            return send_json(self, 404, {'error': 'not found: %s' % name})
        ctype = 'application/vnd.apple.mpegurl' if name.endswith('.m3u8') else 'video/mp2t'
        self.send_response(200)
        self.send_header('Content-Type', ctype)
        self.send_header('Content-Length', str(os.path.getsize(target)))
        self.end_headers()
        # 分块流式发送：整文件 read() 进内存在大分片上会白占内存
        with open(target, 'rb') as f:
            shutil.copyfileobj(f, self.wfile)


class Server(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True


def main():
    global ASSETS_DIR, MODE_FILE

    parser = argparse.ArgumentParser(description='fake Emby for Vplay regression')
    parser.add_argument('--port', type=int, default=18096)
    parser.add_argument('--mode', choices=('a', 'b', 'j'), default=None,
                        help='初始模式；省略则读 assets 目录下的 mode.txt（默认 b）')
    parser.add_argument('--assets', default=DEFAULT_ASSETS,
                        help='HLS 素材与 mode.txt 所在目录（默认 build/fake-emby）')
    args = parser.parse_args()

    ASSETS_DIR = os.path.abspath(args.assets)
    MODE_FILE = os.path.join(ASSETS_DIR, 'mode.txt')
    os.makedirs(ASSETS_DIR, exist_ok=True)
    if args.mode:
        with open(MODE_FILE, 'w', encoding='utf-8') as f:
            f.write(args.mode)

    try:
        srv = Server(('127.0.0.1', args.port), Handler)
    except OSError as exc:
        sys.stderr.write('端口 %d 无法监听（可能已被占用）：%s\n' % (args.port, exc))
        return 1
    sys.stderr.write('fake-emby listening on 127.0.0.1:%d assets=%s mode=%s\n'
                     % (args.port, ASSETS_DIR, current_mode()))
    sys.stderr.flush()
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        sys.stderr.write('\n已停止 fake-emby\n')
    finally:
        srv.server_close()
    return 0


if __name__ == '__main__':
    sys.exit(main())
