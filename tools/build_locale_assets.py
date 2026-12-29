"""Build offline Android UI dictionaries from NAI Utility Tool Release132 (GPL-3.0).

Use the local Git revision or --source /path/to/assets/i18n. This does not
download translations or depend on the Android SDK. Manual mobile labels are
stored in locale_mobile.txt, ordered like CODES. The Chinese text is the key.
"""
import argparse
import json
from pathlib import Path
import re
import subprocess
import unicodedata

ROOT = Path(__file__).resolve().parent.parent
DEST = ROOT / "app/src/main/assets/i18n"
REV = "bc9eb4b77d04ce6751d475909116cac695f873cf"
CODES = "zh_cn zh_tw en_us ja_jp ko_kr ru_ru de_de fr_fr es_es la_001".split()
# Reuse matching PC labels for wording that differs slightly on Android.
ALIASES = {
    "生成图片": "生成", "开始生成": "生成", "查看额度": "额度管理...", "查看超分": "超分",
    "接入 API": "添加 API", "接入 NovelAI": "添加 API", "生成张数": "请求次数",
    "图片尺寸": "图像尺寸", "尺寸预设": "使用预设分辨率", "亮色": "浅色", "暗色": "深色",
    "新图到达时回到顶部": "生成后历史记录回顶", "流式预览": "流式生成预览", "显示等待动画": "生成等待动画",
    "标签和别名补全": "启用自动补全", "高亮提示词权重": "权重高亮", "重置输入框高度": "恢复默认提示词区域高度",
    "展开通配符": "启用抽卡器", "仅展开 __词库名__ 语法": "抽卡器双-双下划线封闭语法",
    "记住提示词和生成参数": "记住上次的提示词和参数", "新生成图片去除元数据": "全局元数据消除",
    "新图 1 秒内禁止删除": "新图片删除保护", "更换文件夹": "选择文件夹",
    "标签反推": "图片反推", "反推模型": "反推模型设置", "开始反推": "全局推理",
    "角色标签阈值": "角色置信度阈值", "常规标签阈值": "通用置信度阈值", "添加作品标签": "添加作品 tag",
    "添加角色标签": "添加角色 tag", "下划线替换为空格": "下划线转为空格", "导入参数": "导入图片参数",
    "导入生成参数": "导入图片参数", "追加到已有角色": "追加到现有角色", "应用到生成页": "发送到生图",
    "应用到重绘": "发送到重绘", "发送去检视": "发送到检视", "应用结果": "应用",
    "仅收藏": "只看收藏", "缩略图大小": "图库图片大小", "已收藏": "收藏",
    "使用全部参数": "使用参数", "复用参数": "使用参数", "仅使用种子": "使用种子",
    "复制图片": "复制", "删除图片": "删除", "删除记录": "删除", "导出图片": "导出",
    "增强 · Enhance": "增强", "氛围迁移 · Vibe": "氛围迁移", "通配符词库": "抽卡器",
    "图片预览": "预览图片", "更换图片": "选择图片...", "选择图片": "选择图片...",
    "规范化提示词": "规范化提示词...", "生成预览": "预览图片", "预计消耗": "预计消耗",
    "连续重试上限": "错误处理", "保存设置": "保存", "运行": "开始运行",
    "最小间隔（秒）": "最短间隔（秒）", "最大间隔（秒）": "最长间隔（秒）",
    "请求间隔": "请求节奏", "生成后自动超分": "自动超分", "生成后自动后期": "自动套用后期预设",
    "独立随机风格词": "随机风格词", "新预设名称": "预设名称", "另存为预设": "另存为",
    "随机权重": "随机添加权重", "每次抽取数量": "随机选择标签数量", "每张抽取数量": "随机选择标签数量",
    "角色正面提示词": "角色提示词", "归中": "重置为中心", "指定位置": "自定义位置",
    "角色与风格": "角色 + 风格", "参考图": "参考图片", "轻度": "简略", "标准": "常规",
    "输入正面提示词…": "输入提示词...", "换图": "选择图片...", "确认删除": "删除",
    "正面开头": "正面", "负面开头": "负面", "CFG 再缩放 · 0 关闭": "CFG 再缩放",
    "局部重绘": "遮罩重绘", "整图降噪": "降噪重绘", "重绘强度": "重绘幅度", "降噪强度": "重绘幅度",
    "噪声": "加噪", "增强等级": "增强幅度", "仅显示遮罩": "仅预览遮罩",
    "遮罩工具": "遮罩操作", "修剪画布": "裁剪画布", "适应屏幕": "适配窗口", "缩小视图": "缩小",
    "放大视图": "放大", "放弃": "舍弃", "确认生成": "生成", "上次种子": "恢复上次使用的种子",
    "正在停止": "正在停止...", "停止中": "正在停止...", "额度保护": "资产保护模式",
    "拦截超过 28 步的请求": "阻止过大步数（超过 28 步）", "刷新额度": "刷新", "调用策略": "调用模式",
    "剩余额度最多": "最多额度", "剩余额度最少": "最少额度", "移除": "移除 API",
    "额度概览": "额度管理", "NovelAI API 密钥": "API Token:", "确认清除": "删除",
    "返回生成": "生成", "后期预览": "预览图片", "选择后期图片": "选择图片...", "效果链": "已应用效果",
    "切换工作区": "切换工作区", "本地模型": "超分模型", "重置种子": "种子",
    "启用参考": "恢复参考", "启用角色": "恢复角色", "添加一条": "添加一行",
    "导入底图参数": "导入图片参数", "展开角色": "展开角色提示词", "保存预设": "保存",
    "开始局部重绘": "遮罩重绘", "开始整图降噪": "降噪重绘", "选择底图": "选择图片...",
    "默认": "恢复默认", "移除 API 密钥": "移除 API",
}

# Reuse source vocabulary and format markers for the equivalent mobile controls.
# Templates run after the mobile overrides so a shortening also applies to aliases.
FORMATS = {
    "随机权重 · 0.5–2.0": "{随机权重} · 0.5–2.0",
    "随机氛围迁移": "{随机氛围参考}", "已开启": "{开启}", "换一组": "{再抽一次}",
    "清空全部提示词？": "{清空全部提示词}?", "请先选择图片": "{请先选择图片。}",
    "重置生成参数？": "{重置生成参数}?", "1  接入 NovelAI": "1  {接入 NovelAI}",
    "选择目录": "{选择文件夹}", "关闭大图": "{退出预览}", "另存为 PNG": "{另存为} PNG",
    "检视大图": "{全屏预览}", "使用实际提示词": "{使用随机化后的实际提示词}",
    "无法打开系统文件管理器": "{系统无法打开文件管理器。}", "系统文件选择器不可用": "{系统无法打开文件管理器。}",
    "检视预览": "{图片预览}", "生成参数": "{生成设置}", "配置反推模型": "{反推模型设置}",
    "NovelAI 官方": "{NovelAI（官方）}", "自定义 HTTPS": "{自定义接口} · HTTPS",
    "后期全屏预览": "{后期} · {全屏预览}", "后期原图": "{后期} · {原图}",
    "导入 JSON": "{导入...} JSON", "导出 PNG": "{导出} PNG", "清空后期图片？": "{清空后期图片}?",
    "看原图": "{查看原图}", "看效果": "{查看效果}", "转换结果": "{转换结果...}",
    "通配符": "{通配符词库}", "替换正面提示词": "{替换正面}",
    "导入外部图片": "{加载图片}", "导出黑白遮罩 PNG": "{导出遮罩 PNG}",
    "负面质量词": "{添加负面质量词}", "生成中…": "{正在生成…}", "仅使用 CPU": "{仅 CPU}",
    "保存 PNG": "{保存} PNG", "分辨率": "{图像尺寸}", "清空超分图片？": "{清空超分图片}?",
    "结果发往后期": "{发送到后期}", "结果发往重绘": "{发送到重绘}",
    "超分全屏预览": "{超分} · {全屏预览}", "超分预览": "{超分} · {图片预览}",
    "信息提取量": "{信息提取}", "导入 Vibe": "{导入...} Vibe", "导入图片": "{加载图片}",
    "已启用": "{已开启}", "仅展开双下划线语法": "{仅展开 __词库名__ 语法}",
    "导入 TXT": "{导入...} TXT", "确认": "{确定}", "试抽": "{试抽预览}",
    "查看超分": "{超分}", "开始生成": "{生成}", "确认生成": "{生成}",
    "角色标签阈值": "{角色置信度阈值}", "角色正面提示词": "{角色提示词}", "添加角色标签": "{添加角色 tag}",
    "角色与风格": "{角色 + 风格}", "展开角色": "{展开角色提示词}",
}

# A few Release132 translations confuse words like "character" and "weight"
# with text glyphs and body weight. Correct the source before resolving aliases.
PC_FIXES = {
    "ko_kr": {
        "角色置信度阈值": "캐릭터 신뢰도 임계값", "角色 + 风格": "캐릭터 + 스타일",
        "角色提示词": "캐릭터 프롬프트", "角色负面提示词": "캐릭터 부정 프롬프트",
        "正面": "긍정 프롬프트", "负面": "부정 프롬프트", "强度": "강도", "倍率": "배율",
        "历史记录": "기록", "生成等待动画": "생성 대기 애니메이션", "信息提取": "정보 추출량",
        "阻止过大尺寸（超过 1024×1024）": "1024×1024 초과 이미지 차단",
        "阻止过大步数（超过 28 步）": "28단계 초과 요청 차단",
        "权重转换": "가중치 변환", "反推模型设置": "태그 추론 모델 설정", "正在停止...": "중지 중…",
        "标签和别名补全": "태그 및 별칭 자동 완성", "检视": "검사", "导出": "내보내기",
        "发送到重绘": "다시 그리기로 보내기", "原图": "원본", "查看效果": "효과 보기",
    },
    "la_001": {"设置": "Optiones", "加载图片": "Imaginem onerare", "生成设置": "Optiones generationis"},
}

PERSON_WORDS = {
    "ko_kr": {"문자": "캐릭터"},
    "fr_fr": {"caractères": "personnages", "Caractère": "Personnage", "caractère": "personnage"},
    "es_es": {"caracteres": "personajes", "Carácter": "Personaje", "carácter": "personaje"},
    "ru_ru": {"символов": "персонажей", "символы": "персонажи", "символа": "персонажа",
              "Удалить символ": "Удалить персонажа", "Символ": "Персонаж"},
    "de_de": {"Zeichenaufforderungen": "Figuren-Prompts", "Zeichen-": "Figuren-",
              "Nur Zeichen": "Nur Figur", "Zeichen löschen": "Figur löschen", "Zeichen": "Figur"},
}


def pc_maps(source):
    result = {}
    for code in CODES:
        filename = f"{code}.json"
        data = (source / filename).read_bytes() if source else subprocess.check_output(
            ["git", "show", f"{REV}:assets/i18n/{filename}"], cwd=ROOT)
        result[code] = json.loads(data.decode("utf-8-sig"))
    return result


def generate(source):
    raw = pc_maps(source)
    # Use complete static strings only. PC formatting arguments and window
    # shortcuts must not be injected into Android's visible interface.
    index = {}
    for key, label in raw["zh_cn"].items():
        label = label.strip()
        if (not re.search(r"[\u4e00-\u9fff]", label) or len(label) > 65 or "{" in label
                or "\n" in label or key.startswith("language.")):
            continue
        if all(raw[code].get(key, "").strip() and "{" not in raw[code][key] for code in CODES):
            index.setdefault(label, key)
    for mobile, desktop in ALIASES.items():
        if desktop in index:
            index[mobile] = index[desktop]
    def source_label(code, label, key):
        if code == "zh_cn":
            return label
        chinese = raw["zh_cn"][key].strip()
        text = PC_FIXES.get(code, {}).get(chinese, raw[code][key].strip()).replace("\u200b", "")
        if "角色" in chinese:
            for before, after in PERSON_WORDS.get(code, {}).items():
                text = text.replace(before, after)
        # Some Korean PC values have neighboring UI strings appended on
        # separate lines. All source labels in our index are single-line.
        return text.splitlines()[0] if code == "ko_kr" else text

    result = {code: {label: source_label(code, label, key) for label, key in index.items()} for code in CODES}
    used = set()
    for i, line in enumerate(Path(__file__).with_name("locale_mobile.txt").read_text("utf-8").splitlines(), 1):
        if not line or line.startswith("#"):
            continue
        values = [value.strip() for value in line.split("|")]
        if len(values) != len(CODES) or not all(values) or values[0] in used:
            raise ValueError(f"Invalid or duplicate mobile entry at line {i}")
        for code, value in zip(CODES, values):
            result[code][values[0]] = value
        used.add(values[0])
    for label, template in FORMATS.items():
        for code, mapping in result.items():
            if code == "zh_cn":
                mapping[label] = label
                continue
            text = re.sub(r"\{([^{}]+)\}", lambda m: mapping[m[1]], template)
            if label.endswith("?") or label.endswith("？"):
                if code in ("ja_jp", "zh_tw"):
                    text = text.removesuffix("?") + "？"
                if code == "es_es":
                    text = "¿" + text
                if code == "fr_fr":
                    text = text.removesuffix("?") + " ?"
            mapping[label] = text.replace("... ", " ").replace("… ", " ")
    for code, mapping in result.items():
        for label, value in mapping.items():
            if (not value or value != value.strip()
                    or any(unicodedata.category(c) in ("Cc", "Cf") for c in value)
                    or any(fragment in value for fragment in ("\ufffd", "锟斤拷", "ï¿½", "â€", "???"))):
                raise ValueError(f"Invalid UI text in {code}: {label!r} -> {value!r}")
            if code == "zh_cn" and value != label:
                raise ValueError(f"Changed original UI label: {label!r}")
    return result


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--source", type=Path)
    cli.add_argument("--check", action="store_true")
    args = cli.parse_args()
    for code, data in generate(args.source).items():
        path = DEST / f"{code}.json"
        contents = json.dumps(data, indent=2, sort_keys=True, ensure_ascii=False) + "\n"
        if args.check:
            if path.read_text("utf-8") != contents:
                raise SystemExit(f"Regenerate {path}")
        else:
            DEST.mkdir(exist_ok=True, parents=True)
            path.write_text(contents, encoding="utf-8", newline="\n")
        print(code, len(data))
