"""把比亚迪用户手册 PDF 转成问问助手的本地知识库 app/src/main/assets/manual.tsv。

用法（pdftotext 来自 Poppler 或 Xpdf）：
    pdftotext -enc UTF-8 手册.pdf manual.txt
    python tools/make_manual.py manual.txt app/src/main/assets/manual.tsv

规则按《2025款宋PLUS DM-i用户手册》调的，换成别的手册可能要改跳过的页数和章节标题的格式。
手册版权归车企所有，生成的文件只供自己使用，不要公开分发。
"""
import sys, re
src, out = sys.argv[1], sys.argv[2]
pages = open(src, encoding='utf-8').read().split('\f')
CJK = r'[\u4e00-\u9fff\u3000-\u303f\uff00-\uffef“”‘’]'
def norm(s):
    s = s.replace('\t', ' ')
    s = re.sub(r'\.{4,}', ' ', s)
    s = re.sub(r'[ \u00a0]+', ' ', s)
    for _ in range(2):
        s = re.sub(r'(%s) (?=%s)' % (CJK, CJK), r'\1', s)
    s = re.sub(r'\n\s*\n+', '\n', s)
    return s.strip()
rows = []
last = ''
head_re = re.compile(r'^\s*(?:\d+\s+)?(\d+-\d+\s+\S+)(?:\s+\d+)?\s*$')
for i, raw in enumerate(pages):
    pno = i + 1
    lines = [l for l in raw.split('\n') if l.strip()]
    if not lines: continue
    chapter = ''
    m = head_re.match(lines[0])
    if m:
        chapter = m.group(1); lines = lines[1:]
    if chapter: last = chapter
    else: chapter = last
    if len(re.findall(r'\d-\d+ \S+ \d+', raw)) >= 3: continue
    if pno <= 12 or '目录' in raw[:40] or '索引' in raw[:30]:
        continue
    # drop lone page/section number lines
    lines = [l for l in lines if not re.fullmatch(r'\s*\d{1,3}\s*', l)]
    text = norm('\n'.join(lines))
    if len(text) < 30: continue
    # chunks of ~500 chars at line boundaries
    buf = ''
    for ln in text.split('\n'):
        if len(buf) + len(ln) > 520 and len(buf) > 150:
            rows.append((pno, chapter, buf)); buf = buf[-80:] + '\n' if len(buf) > 80 else ''
        buf += ln + '\n'
    if buf.strip(): rows.append((pno, chapter, buf))
with open(out, 'w', encoding='utf-8', newline='\n') as f:
    for p, c, t in rows:
        f.write('%d\t%s\t%s\n' % (p, c, t.strip().replace('\t', ' ').replace('\n', '\\n')))
print('chunks', len(rows), 'bytes', sum(len(t.encode()) for _,_,t in rows))
