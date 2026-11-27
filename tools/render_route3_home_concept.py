"""Generate the standalone, static Shelf home design as SVG (no APK or device access)."""
from html import escape
import sys

# Each glyph uses a 24x24 viewport. These are illustration marks, not installed app icons.
ICONS = {
    'chat': ('#1dce79', '<path fill="white" d="M12 4c-5 0-9 3.1-9 7s4 7 9 7h2l4 2-.6-3.1C19.6 15.6 21 13.5 21 11c0-3.9-4-7-9-7Z"/><path stroke="#1dce79" stroke-width="2" stroke-linecap="round" d="M8 11h.1m4 0h.1m4 0h.1"/>'),
    'contacts': ('#ff895a', '<circle cx="12" cy="8" r="3.6" fill="white"/><path fill="white" d="M4.7 19c.2-4.1 2.8-6.2 7.3-6.2s7.1 2.1 7.3 6.2a1 1 0 0 1-1 1H5.7a1 1 0 0 1-1-1Z"/>'),
    'mail': ('#418dee', '<rect x="3" y="5.5" width="18" height="13" rx="2.3" fill="white"/><path d="m4.5 8 7.5 5 7.5-5" fill="none" stroke="#418dee" stroke-width="1.8" stroke-linecap="round"/>'),
    'photo': ('#efedf8', '<path d="M12 12c-8.5-2.4-4.6-11.2 0-7.3 4.6-3.9 8.5 4.9 0 7.3Z" fill="#ff775b"/><path d="M12 12c2.4-8.5 11.2-4.6 7.3 0 3.9 4.6-4.9 8.5-7.3 0Z" fill="#ffc656"/><path d="M12 12c8.5 2.4 4.6 11.2 0 7.3-4.6 3.9-8.5-4.9 0-7.3Z" fill="#68cdbc"/><path d="M12 12c-2.4 8.5-11.2 4.6-7.3 0-3.9-4.6 4.9-8.5 7.3 0Z" fill="#a68ded"/><circle cx="12" cy="12" r="2.4" fill="white"/>'),
    'music': ('#a36bf2', '<path fill="white" d="M9 6.2a1 1 0 0 1 .8-1l9-2v13.4c0 1.8-1.7 3.1-3.7 3.1s-3.1-.9-3.1-2.2c0-1.7 1.8-3.1 3.8-3.1h1V8l-5.7 1.3v9.2c0 1.7-1.7 3.1-3.7 3.1s-3.1-.9-3.1-2.2c0-1.7 1.8-3.1 3.8-3.1H9Z"/>'),
    'camera': ('#69778a', '<path fill="#e8edf4" d="M4 7h4l1.4-2h5.2L16 7h4a1.8 1.8 0 0 1 1.8 1.8v8.4A1.8 1.8 0 0 1 20 19H4a1.8 1.8 0 0 1-1.8-1.8V8.8A1.8 1.8 0 0 1 4 7Z"/><circle cx="12" cy="13" r="4" fill="#414d60"/><circle cx="12" cy="13" r="2" fill="#a2c2ec"/>'),
    'notes': ('#f6ce68', '<path fill="#fff9dc" d="M5 3.5h14v17H5z"/><path d="M8 8h8M8 12h8m-8 4h5" stroke="#ae7128" stroke-width="1.5" stroke-linecap="round"/>'),
    'calendar': ('#faf6f4', '<rect x="3.7" y="5" width="16.6" height="15" rx="3" fill="#fff" stroke="#ed735e" stroke-width="1.6"/><path d="M7.8 4v3m8.4-3v3M5 9h14" fill="none" stroke="#ed735e" stroke-width="1.7" stroke-linecap="round"/><path fill="#ed735e" d="M8 12h2.5v2.5H8zm5.5 0H16v2.5h-2.5zM8 16h2.5v2.5H8z"/>'),
    'files': ('#64adff', '<path fill="#f1f7ff" d="M3 6.5a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2Z"/><path d="M5 9h14" stroke="#9cc8fc" stroke-width="1.6"/>'),
    'maps': ('#59beb4', '<path d="m3 6 6-2 6 2 6-2v14l-6 2-6-2-6 2Z" fill="#daf4e7"/><path d="m4 15 5-4 6 1 5-5M9 5v12m6-10v12" fill="none" stroke="#76bdba" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"/><circle cx="15" cy="12" r="2.5" fill="#3486de"/>'),
    'train': ('#4876ed', '<rect x="5" y="3.5" width="14" height="15" rx="4" fill="white"/><rect x="7.5" y="6" width="9" height="5" rx="1" fill="#4876ed"/><path d="m8 18-2 3m10-3 2 3" stroke="white" stroke-width="1.7" stroke-linecap="round"/><path d="M8 15h.1m8 0h.1" stroke="#4876ed" stroke-width="2" stroke-linecap="round"/>'),
    'pin': ('#f38573', '<path d="M12 21s6.7-6.6 6.7-11.1a6.7 6.7 0 1 0-13.4 0C5.3 14.4 12 21 12 21Z" fill="white"/><circle cx="12" cy="10" r="2.6" fill="#f38573"/>'),
    'game': ('#9365e9', '<path d="M8.3 7h7.4c3 0 4.3 2.2 5.2 6.4.8 4.2-1.5 5.4-4.4 2.5l-1.1-1.1H8.6l-1.1 1.1c-2.9 2.9-5.2 1.7-4.4-2.5C4 9.2 5.3 7 8.3 7Z" fill="white"/><path d="M8 9.7v4M6 11.7h4m5-.1h.1m2.5 0h.1" stroke="#9365e9" stroke-width="1.7" stroke-linecap="round"/>'),
    'blocks': ('#f4a151', '<rect x="4" y="4" width="7" height="7" rx="1.5" fill="#fff6ce"/><rect x="13" y="4" width="7" height="7" rx="1.5" fill="#fff"/><rect x="4" y="13" width="7" height="7" rx="1.5" fill="#ffda89"/><rect x="13" y="13" width="7" height="7" rx="1.5" fill="#fff6ce"/>'),
    'bolt': ('#ef6f8f', '<path d="M13.2 2.8 5.4 14h6L10.7 21 19 9.5h-6.4Z" fill="white"/>'),
    'clock': ('#373f52', '<circle cx="12" cy="12" r="8.2" fill="none" stroke="#f2f4fe" stroke-width="1.8"/><path d="M12 6.9v5.6l3.7 2.2" fill="none" stroke="#f2f4fe" stroke-width="1.8" stroke-linecap="round"/>'),
    'cloud': ('#65aaf4', '<circle cx="14.7" cy="9" r="4.2" fill="#ffdb7d"/><path d="M6.7 18.5a3.7 3.7 0 1 1 1-7.2 4.6 4.6 0 0 1 8.5 1.8h1.1a2.7 2.7 0 0 1 0 5.4Z" fill="white"/>'),
    'tools': ('#8792a6', '<path d="M20 5.5a5.2 5.2 0 0 1-6.6 6.8L7 19.7a2.1 2.1 0 0 1-3-3l7.3-6.7A5.2 5.2 0 0 1 18 3.4l-3 3 2.1 2.1Z" fill="#f2f5fb"/>'),
}
ICONS.update({
    'call': ('#28be7b', '<path d="M7 4c-2.5 0-3.5 1.3-2.5 5.2a16 16 0 0 0 10.2 10.2c3.8 1 5.3.1 5.3-2.4l-4-2.8-2.4 2.1a12 12 0 0 1-5.9-6L9.8 8Z" fill="white"/>'),
    'people': ('#5388ed', '<circle cx="8.5" cy="9" r="3" fill="white"/><circle cx="16.8" cy="10" r="2.6" fill="#c5d8ff"/><path d="M3 19a5.5 5.5 0 1 1 11 0Zm12.2 0v-2.3c-.1-1.2-.7-2-1.2-2.6a5 5 0 0 1 7 4.9Z" fill="white"/>'),
    'video': ('#fa716d', '<rect x="3" y="5" width="18" height="14" rx="4" fill="white"/><path d="m10 8 6 4-6 4Z" fill="#fa716d"/>'),
    'mic': ('#cb6fe3', '<rect x="9" y="3" width="6" height="11" rx="3" fill="white"/><path d="M6 10v2a6 6 0 0 0 12 0v-2m-6 8v3m-3 0h6" fill="none" stroke="white" stroke-linecap="round" stroke-width="1.5"/>'),
    'cut': ('#448edb', '<path d="M6 19 18 5m0 14L6 5" stroke="white" stroke-width="1.8" stroke-linecap="round"/><circle cx="6" cy="19" r="2.6" fill="#448edb" stroke="white" stroke-width="1.8"/><circle cx="18" cy="19" r="2.6" fill="#448edb" stroke="white" stroke-width="1.8"/>'),
    'calc': ('#6e83ad', '<rect x="5" y="3" width="14" height="18" rx="3" fill="white"/><path d="M8 7h8m-8 5h2m4 0h2m-8 4h2m4 0h2" stroke="#6e83ad" stroke-width="1.8" stroke-linecap="round"/>'),
    'tasks': ('#30aa96', '<rect x="5" y="4" width="14" height="16" rx="3" fill="white"/><path d="m8 10 2 2 5-5m-6 9h6" fill="none" stroke="#30aa96" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"/>'),
    'doc': ('#557cef', '<path d="M6 3h8l4 4v14H6Z" fill="white"/><path d="M9 10h6m-6 3h6m-6 3h4" fill="none" stroke="#557cef" stroke-width="1.5" stroke-linecap="round"/>'),
    'wheel': ('#a485e1', '<circle cx="12" cy="12" r="8" fill="none" stroke="white" stroke-width="1.8"/><path d="M5 11h14m-7 0v8" stroke="white" stroke-width="1.7"/><circle cx="12" cy="12" r="2.4" fill="white"/>'),
    'compass': ('#418ef1', '<circle cx="12" cy="12" r="8.5" fill="none" stroke="white" stroke-width="1.7"/><path d="m15.5 7.8-2 6-5 2.4 2-6Z" fill="white"/>'),
    'ticket': ('#f4975a', '<path d="M3 7h18v3a2 2 0 0 0 0 4v3H3v-3a2 2 0 0 0 0-4Z" fill="white"/><path d="M15 8.5v7" stroke="#f4975a" stroke-width="1.6" stroke-dasharray="2 1.5"/>'),
    'star': ('#f3a344', '<path d="m12 3 2.7 5.5 6.1.9-4.4 4.3 1 6.1-5.4-2.9-5.4 2.9 1-6.1-4.4-4.3 6.1-.9Z" fill="white"/>'),
    'target': ('#eb7179', '<circle cx="12" cy="12" r="7" fill="none" stroke="white" stroke-width="1.8"/><circle cx="12" cy="12" r="2.9" fill="white"/><path d="M12 2v4m0 12v4M2 12h4m12 0h4" stroke="white" stroke-width="1.5"/>'),
    'chess': ('#577fad', '<path d="M8 3.5h2.4v3h3.2v-3H16v6l-2 2.6 1.1 5.6H17v2.7H7v-2.7h1.9l1.1-5.6L8 9.5Z" fill="white"/>'),
    'health': ('#f7788f', '<path d="M12 20S3 15 3 9.3a4.5 4.5 0 0 1 9-1 4.5 4.5 0 0 1 9 1c0 5.7-9 10.7-9 10.7Z" fill="white"/>'),
})
GROUPS = (
    ('社交通讯', 'chat contacts mail call people video mic'),
    ('工具', 'notes files doc calc tasks clock cloud'),
    ('拍摄美化', 'camera photo cut maps pin'),
    ('影音娱乐', 'video music mic photo cloud files'),
    ('游戏', 'game blocks bolt star'),
    ('出行导航', 'maps train compass wheel ticket pin'),
)

W, H = 390, 844
BOARD = 169
PADDING = 14
CELL = 63
STEP = 78
MINI = 26
MINI_STEP = 33


def folder_icons(names):
    """Share the Android overview's <=4 direct / >4 overflow rule."""
    entries = names.split()
    if len(entries) <= 4:
        return [(key,) for key in entries]
    return [(key,) for key in entries[:3]] + [tuple(entries[3:7])]


def concept():
    print(f'<svg xmlns="http://www.w3.org/2000/svg" width="{W * 2}" height="{H * 2}" viewBox="0 0 {W} {H}" role="img" aria-labelledby="title desc">')
    print('<title id="title">Shelf 首页布局预览</title><desc id="desc">按用户参考，双列文件夹、2×2 大格和右下缩略入口。插画图标与底板仅供结构预览，非真机截图。</desc>')
    print('''<defs>
    <linearGradient id="wall" x2="65%" y2="100%"><stop offset="0" stop-color="#1f3554"/><stop offset=".44" stop-color="#324d69"/><stop offset="1" stop-color="#1b2b3f"/></linearGradient>
    <radialGradient id="light"><stop offset="0" stop-color="#b0c6d6" stop-opacity=".34"/><stop offset="1" stop-color="#6d9bbd" stop-opacity="0"/></radialGradient>
    <linearGradient id="folder" x2="15%" y2="100%"><stop offset="0" stop-color="#f3f7ff" stop-opacity=".18"/><stop offset="1" stop-color="#dbe9ff" stop-opacity=".10"/></linearGradient>
    <style>text {font-family:'OPPO Sans 4.0 SC','Noto Sans CJK SC',sans-serif}</style>
    </defs>''')
    print(f'<rect width="{W}" height="{H}" fill="url(#wall)"/>')
    print('<ellipse cx="310" cy="440" rx="280" ry="510" fill="url(#light)"/>')
    # Canvas reserves the window's top/bottom space but does not simulate system status/nav bars.
    print('<rect x="20" y="58" width="350" height="48" rx="24" fill="#f2f6ff" fill-opacity=".16" stroke="#dce8fc" stroke-opacity=".20" stroke-width=".8"/>')
    print('<circle cx="43" cy="81" r="7" stroke="#d4dfef" stroke-width="1.8" fill="none"/><path stroke="#d4dfef" stroke-width="1.8" stroke-linecap="round" d="m48.2 86.2 5 5"/>')
    text(66, 88, '搜索应用', 17, '#d4dfef', 'start')
    for index, (label, apps) in enumerate(GROUPS):
        x, y = 20 + (index % 2) * 181, 126 + (index // 2) * 217
        cells = folder_icons(apps)
        print(f'<g data-category="{escape(label)}" transform="translate({x} {y})">')
        print(f'<rect width="{BOARD}" height="{BOARD}" rx="28" fill="url(#folder)" stroke="#e4eeff" stroke-opacity=".24" stroke-width=".8"/>')
        for slot, entries in enumerate(cells):
            xx, yy = PADDING + (slot % 2) * STEP, PADDING + (slot // 2) * STEP
            kind = 'direct' if len(entries) == 1 and (len(apps.split()) <= 4 or slot < 3) else 'overflow'
            print(f'<g data-slot="{slot}" data-role="{kind}" transform="translate({xx} {yy})">')
            if kind == 'direct':
                icon(entries[0], 0, 0, CELL)
            else:
                for mini_index, key in enumerate(entries):
                    icon(key, 2 + (mini_index % 2) * MINI_STEP, 2 + (mini_index // 2) * MINI_STEP, MINI)
            print('</g>')
        text(BOARD / 2, BOARD + 27, label, 15, '#f2f5fc', 'middle', 500)
        print('</g>')
    text(W / 2, 819, '布局预览 · 示例图标与参考底板', 11, '#c4d0e1', 'middle')
    print('</svg>')


def icon(key, x, y, size):
    fill, glyph = ICONS[key]
    print(f'<g transform="translate({x} {y}) scale({size / 24})"><rect width="24" height="24" rx="6" fill="{fill}"/>{glyph}</g>')


def text(x, y, value, size, fill, anchor, weight=400):
    print(f'<text x="{x}" y="{y}" fill="{fill}" text-anchor="{anchor}" font-size="{size}" font-weight="{weight}">{escape(value)}</text>')


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    concept()
