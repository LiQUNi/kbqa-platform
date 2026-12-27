// 由人工选定的章节（evidence-sections.json）生成 data/eval/evidence.jsonl。
// 行号、标题链、截取 hash 与摘录都是机械字段，由本脚本计算，避免手写错位；人工只负责
// 选择“哪个章节支持哪条事实”。生成后必须用 validate-dataset.mjs 复核。
// 用法：node docs/kbqa-optimization-v1/eval/tools/build-section-evidence.mjs --root .
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';

const argValue = (name) => {
  const index = process.argv.indexOf(name);
  return index > 0 ? process.argv[index + 1] : undefined;
};
const root = path.resolve(argValue('--root') ?? '.');
const versionDir = path.join(root, 'docs', 'kbqa-optimization-v1');
const dataDir = path.join(versionDir, 'data');
const evalDir = path.join(dataDir, 'eval');
const readText = (file) => fs.readFileSync(file, 'utf8').replace(/^\uFEFF/, '');
const sha256 = (text) => crypto.createHash('sha256').update(text, 'utf8').digest('hex');

const manifest = JSON.parse(readText(path.join(dataDir, 'corpus-manifest.json')));
const sections = JSON.parse(readText(path.join(evalDir, 'evidence-sections.json')));
const docByKey = new Map(manifest.documents.map((doc) => [doc.docKey, doc]));
const cache = new Map();
const linesOf = (docKey) => {
  if (!cache.has(docKey)) {
    const doc = docByKey.get(docKey);
    if (!doc) throw new Error('未知 docKey: ' + docKey);
    cache.set(docKey, readText(path.join(root, doc.path)).split('\n').map((line) => line.replace(/\r$/, '')));
  }
  return cache.get(docKey);
};

const HEADING = /^(#{1,6})\s+(.+)$/;
const output = [];
for (const item of sections.items) {
  const lines = linesOf(item.docKey);
  const index = lines.findIndex((line) => line.trim() === item.heading.trim());
  if (index < 0) throw new Error(item.evidenceId + ' 找不到章节标题: ' + item.heading);
  const level = lines[index].match(HEADING)[1].length;
  const chain = [];
  for (let cursor = index; cursor >= 0; cursor--) {
    const match = lines[cursor].match(HEADING);
    if (match && match[1].length < level && (chain.length === 0 || match[1].length < chain[0].level)) {
      chain.unshift({ level: match[1].length, text: match[2].trim() });
      if (match[1].length === 1) break;
    }
  }
  let end = lines.length;
  for (let cursor = index + 1; cursor < lines.length; cursor++) {
    const match = lines[cursor].match(HEADING);
    if (match && match[1].length <= level) {
      end = cursor;
      break;
    }
  }
  while (end > index + 1 && lines[end - 1].trim() === '') end--;
  const excerptLines = lines.slice(index, end);
  const text = excerptLines.join('\n');
  output.push({
    evidenceId: item.evidenceId,
    docKey: item.docKey,
    versionLabel: docByKey.get(item.docKey).versionLabel,
    sectionPath: [...chain.map((entry) => entry.text), lines[index].match(HEADING)[2].trim()],
    lineStart: index + 1,
    lineEnd: end,
    excerptSha256: sha256(text),
    excerpt: text.replace(/\s+/g, ' ').trim().slice(0, 240),
    factSummary: item.factSummary,
  });
}

const file = path.join(evalDir, 'evidence.jsonl');
fs.writeFileSync(file, output.map((item) => JSON.stringify(item)).join('\n') + '\n', 'utf8');
console.log(JSON.stringify({ written: path.relative(root, file), count: output.length }));
