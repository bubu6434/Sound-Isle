'''
Function:
    桌面版入口：内置 Flask 服务 + WebView2 窗口，双击即用，不依赖浏览器。

    - 服务只监听 127.0.0.1，端口自动从 5000 往后找空闲端口
    - 窗口关闭后进程退出（Flask 跑在守护线程里）
    - 下载目录固定为程序旁边的 downloads 文件夹
'''
import os
import sys
import time
import socket
import threading
import urllib.request
import urllib.error


def base_dir():
    if getattr(sys, 'frozen', False):
        return os.path.dirname(sys.executable)
    return os.path.dirname(os.path.abspath(__file__))


BASE = base_dir()
os.environ.setdefault('SOUNDTRACK_DOWNLOAD_DIR', os.path.join(BASE, 'downloads'))
for _d in (os.environ['SOUNDTRACK_DOWNLOAD_DIR'], BASE):
    try:
        os.makedirs(_d, exist_ok=True)
    except Exception:
        pass

# musicdl 会在当前工作目录下生成 musicdl_outputs，切到可写目录
try:
    os.chdir(BASE)
except Exception:
    pass

# 打包后 app.py 位于 sys._MEIPASS；源码运行时位于 BASE\app
if os.path.isdir(os.path.join(BASE, 'app')):
    sys.path.insert(0, os.path.join(BASE, 'app'))
else:
    sys.path.insert(0, BASE)
sys.path.insert(0, BASE)

import soundtrack_app as webapp  # noqa: E402  用唯一模块名，避免与包内同名模块冲突


LOG_PATH = os.path.join(BASE, 'error.log')


def log_exc(tag):
    import traceback
    try:
        with open(LOG_PATH, 'a', encoding='utf-8') as f:
            f.write(f'\n[{time.strftime("%Y-%m-%d %H:%M:%S")}] {tag}\n')
            f.write(traceback.format_exc())
    except Exception:
        pass


def free_port(start=5000, end=5150):
    for p in range(start, end):
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
            if s.connect_ex(('127.0.0.1', p)) != 0:
                return p
    raise RuntimeError('no free port')


def serve(port):
    try:
        webapp.app.run(host='127.0.0.1', port=port, threaded=True, debug=False, use_reloader=False)
    except Exception:
        log_exc(f'flask serve failed on port {port}')


def wait_ready(port, timeout=60):
    url = f'http://127.0.0.1:{port}/'
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            with urllib.request.urlopen(url, timeout=1):
                return True
        except urllib.error.HTTPError:
            return True  # 服务已响应，只是状态码非 2xx 也算起来了
        except Exception:
            time.sleep(0.15)
    return False


# ----------------------------------------------------------------------
# v1.7.0：蓝牙耳机 / 键盘多媒体键控制（全局低级键盘钩子，只吃播放类按键）
# ----------------------------------------------------------------------
STATE = {'playing': False}


def watch_playing(window):
    '''轮询网页里的 audio 状态，用于判断后台时要不要接管媒体键'''
    js = "!!(document.querySelector('audio') && !document.querySelector('audio').paused)"
    while True:
        time.sleep(1.5)
        try:
            STATE['playing'] = bool(window.evaluate_js(js))
        except Exception:
            pass


def start_media_keys(window):
    import ctypes
    from ctypes import wintypes

    user32 = ctypes.WinDLL('user32', use_last_error=True)
    kernel32 = ctypes.WinDLL('kernel32', use_last_error=True)

    WH_KEYBOARD_LL = 13
    WM_KEYDOWN, WM_KEYUP = 0x0100, 0x0101
    WM_SYSKEYDOWN, WM_SYSKEYUP = 0x0104, 0x0105
    MAP = {0xB3: 'toggle', 0xB0: 'next', 0xB1: 'prev', 0xB2: 'pause'}

    class KBDLLHOOKSTRUCT(ctypes.Structure):
        _fields_ = [('vkCode', wintypes.DWORD), ('scanCode', wintypes.DWORD),
                    ('flags', wintypes.DWORD), ('time', wintypes.DWORD),
                    ('dwExtraInfo', ctypes.c_void_p)]

    HOOKPROC = ctypes.WINFUNCTYPE(ctypes.c_ssize_t, ctypes.c_int, wintypes.WPARAM, wintypes.LPARAM)
    last = {'t': 0.0}

    def own_foreground():
        try:
            hwnd = user32.GetForegroundWindow()
            pid = wintypes.DWORD()
            user32.GetWindowThreadProcessId(hwnd, ctypes.byref(pid))
            return pid.value == os.getpid()
        except Exception:
            return False

    def dispatch(cmd):
        now = time.time()
        if now - last['t'] < 0.30:
            return
        last['t'] = now
        if os.environ.get('SOUNDTRACK_DEBUG_KEYS'):
            try:
                with open(os.path.join(BASE, 'keys.log'), 'a', encoding='utf-8') as f:
                    f.write(f'{time.strftime("%H:%M:%S")} {cmd}\n')
            except Exception:
                pass
        try:
            window.evaluate_js(f"window.mediaCmd && mediaCmd('{cmd}')")
        except Exception:
            pass

    def on_key(nCode, wParam, lParam):
        try:
            if nCode == 0:
                info = ctypes.cast(lParam, ctypes.POINTER(KBDLLHOOKSTRUCT)).contents
                cmd = MAP.get(info.vkCode)
                if cmd and (own_foreground() or STATE['playing']):
                    if wParam in (WM_KEYDOWN, WM_SYSKEYDOWN):
                        dispatch(cmd)
                    return 1  # 吞掉，避免 WebView2 再处理一次造成双触发
        except Exception:
            pass
        return user32.CallNextHookEx(None, nCode, wParam, lParam)

    proc = HOOKPROC(on_key)
    user32.SetWindowsHookExW.argtypes = [ctypes.c_int, HOOKPROC, wintypes.HINSTANCE, wintypes.DWORD]
    user32.SetWindowsHookExW.restype = ctypes.c_void_p
    user32.CallNextHookEx.argtypes = [ctypes.c_void_p, ctypes.c_int, wintypes.WPARAM, wintypes.LPARAM]
    user32.CallNextHookEx.restype = ctypes.c_ssize_t
    kernel32.GetModuleHandleW.argtypes = [wintypes.LPCWSTR]
    kernel32.GetModuleHandleW.restype = ctypes.c_void_p

    hmod = kernel32.GetModuleHandleW(None)
    hook = user32.SetWindowsHookExW(WH_KEYBOARD_LL, proc, hmod, 0)
    if not hook:
        err = ctypes.get_last_error()
        try:
            with open(LOG_PATH, 'a', encoding='utf-8') as f:
                f.write(f'\n[{time.strftime("%Y-%m-%d %H:%M:%S")}] media key hook failed err={err}\n')
        except Exception:
            pass
        return

    threading.Thread(target=watch_playing, args=(window,), daemon=True).start()

    msg = wintypes.MSG()
    while user32.GetMessageW(ctypes.byref(msg), None, 0, 0) > 0:
        user32.TranslateMessage(ctypes.byref(msg))
        user32.DispatchMessageW(ctypes.byref(msg))


def main():
    # WebView2：允许非用户手势自动播放（蓝牙耳机按播放键时没有 DOM 手势），
    # 并关掉 Chromium 自带的媒体键接管，避免和我们的钩子双触发
    os.environ.setdefault(
        'WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS',
        '--autoplay-policy=no-user-gesture-required --disable-features=HardwareMediaKeyHandling',
    )
    port = free_port()
    threading.Thread(target=serve, args=(port,), daemon=True).start()
    if not wait_ready(port):
        try:
            import ctypes
            ctypes.windll.user32.MessageBoxW(None, '服务启动失败，请重试。', '声屿', 0x10)
        except Exception:
            pass
        return 1

    import webview

    window = webview.create_window(
        '声屿 · Sound Isle',
        f'http://127.0.0.1:{port}/',
        width=1220,
        height=860,
        min_size=(900, 640),
        background_color='#0b0b10',
        text_select=False,
        confirm_close=False,
    )
    threading.Thread(target=start_media_keys, args=(window,), daemon=True).start()
    webview.start(gui='edgechromium', private_mode=False, storage_path=os.path.join(BASE, '.webview'))
    del window
    return 0


if __name__ == '__main__':
    try:
        code = main()
    except Exception:
        log_exc('main failed')
        code = 1
    # Flask 在守护线程里，主线程要显式退出
    os._exit(code)