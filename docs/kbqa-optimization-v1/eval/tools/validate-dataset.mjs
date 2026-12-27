// S1 数据集校验器：校验 corpus-manifest / evidence / dev / holdout / qrels / split-manifest / protocol。
// 用法：
//   node docs/kbqa-optimization-v1/eval/tools/validate-dataset.mjs --root .
//   node docs/kbqa-optimization-v1/eval/tools/validate-dataset.mjs --root . --self-test
// 只读仓库文件；输出 JSON 报告，errors 非空时退出码 1。
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';

const VERSION_DIR = path.join('docs', 'kbqa-optimization-v1');
const DATA_DIR = path.join(VERSION_DIR, 'data');
const EVAL_DIR = path.join(DATA_DIR, 'eval');
const SCHEMA_NEGATIVE_DIR = path.join(VERSION_DIR, 'eval', 'schema-negative');

const TAGS = ['fact', 'policy', 'procedure', 'numeric', 'table', 'multi-hop',
  'version-conflict', 'paraphrase', 'trap', 'no-answer', 'multi-turn'];
const REFUSAL_REASONS = ['not-in-corpus', 'historical-version', 'wrong-premise', 'missing-field', 'out-of-scope'];
const SOURCE_TYPES = ['simulated', 'public-summary', 'public-snapshot'];
const CASE_SOURCES = ['existing-eval', 'authored', 'user-review'];
const CASE_ID = /^[a-z]{2,4}-[0-9]{3}$/;
const DOC_KEY = /^[a-z0-9][a-z0-9-]*(\/[a-z0-9][a-z0-9-]*)*$/;
const EVIDENCE_ID = /^ev-[a-z0-9][a-z0-9-]*$/;
const SHA256 = /^[a-f0-9]{64}$/;

const argValue = (name) => {
  const index = process.argv.indexOf(name);
  return index > 0 ? process.argv[index + 1] : undefined;
};
const root = path.resolve(argValue('--root') ?? '.');
const selfTest = process.argv.includes('--self-test');
const readText = (file) => fs.readFileSync(file, 'utf8').replace(/^\uFEFF/, '');
const sha256 = (text) => crypto.createHash('sha256').update(text, 'utf8').digest('hex');
const fileSha256 = (file) => crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex');

function readJson(file) {
  return JSON.parse(readText(file));
}

function readJsonl(file) {
  if (!fs.existsSync(file)) {
    throw new Error('缺少数据文件: ' + path.relative(root, file));
  }
  const text = readText(file);
  const rows = [];
  for (const [index, raw] of text.split('\n').entries()) {
    const line = raw.replace(/\r$/, '');
    if (!line.trim()) continue;
    try {
      rows.push(JSON.parse(line));
    } catch (e) {
      throw new Error(path.basename(file) + ':' + (index + 1) + ' 不是合法 JSON: ' + e.message);
    }
  }
  return rows;
}

const isObject = (value) => value !== null && typeof value === 'object' && !Array.isArray(value);
const isInt = (value) => Number.isInteger(value);
const isFilled = (value) => typeof value === 'string' && value.trim().length > 0;

function requireFields(errors, code, label, obj, fields) {
  if (!isObject(obj)) {
    errors.push({ code, detail: label + ' 不是对象' });
    return;
  }
  for (const field of fields) {
    if (!(field in obj)) errors.push({ code, detail: label + ' 缺少字段 ' + field });
  }
}

// 原文行区间 hash：行尾 CR 去掉后以 LF 连接，不含末尾换行。
function excerptHash(docText, lineStart, lineEnd) {
  const lines = docText.split('\n').map((line) => line.replace(/\r$/, ''));
  return sha256(lines.slice(lineStart - 1, lineEnd).join('\n'));
}

function normalizeQuestion(text) {
  return (text ?? '').toLowerCase().replace(/[\s\p{P}\p{S}]/gu, '');
}

function trigramJaccard(a, b) {
  const grams = (text) => {
    const set = new Set();
    for (let i = 0; i + 3 <= text.length; i++) set.add(text.slice(i, i + 3));
    return set;
  };
  const left = grams(a);
  const right = grams(b);
  if (!left.size || !right.size) return 0;
  let shared = 0;
  for (const gram of left) if (right.has(gram)) shared++;
  return shared / (left.size + right.size - shared);
}

// bundle = { manifest, evidence[], cases[], qrels[], split, protocol, docs: Map<docKey, text> }
function validateBundle(bundle) {
  const errors = [];
  const warnings = [];
  const { manifest, evidence = [], cases = [], qrels = [], split, protocol } = bundle;
  const docs = bundle.docs instanceof Map ? bundle.docs : new Map(Object.entries(bundle.docs ?? {}));

  requireFields(errors, 'MANIFEST_FIELD', 'corpus-manifest', manifest,
    ['schemaVersion', 'corpusVersion', 'documents']);
  const documents = manifest?.documents ?? [];
  if (!Array.isArray(documents) || documents.length === 0) {
    errors.push({ code: 'MANIFEST_EMPTY', detail: 'corpus-manifest 没有文档' });
  }
  const docByKey = new Map();
  for (const [index, doc] of documents.entries()) {
    const label = 'documents[' + index + ']';
    requireFields(errors, 'DOC_FIELD', label, doc, ['docKey', 'path', 'sha256', 'title', 'versionLabel',
      'sourceType', 'simulatedDisclaimer', 'disclaimerInDocument', 'sourceUrls', 'publisher', 'collectedAt',
      'publishedAt', 'effectiveFrom', 'effectiveTo', 'scope', 'family', 'language', 'lifecycle']);
    if (!DOC_KEY.test(doc.docKey ?? '')) errors.push({ code: 'DOC_KEY_INVALID', detail: label + ' docKey 非法' });
    if (docByKey.has(doc.docKey)) errors.push({ code: 'DOC_KEY_DUPLICATE', detail: doc.docKey });
    else docByKey.set(doc.docKey, doc);
    if (!SOURCE_TYPES.includes(doc.sourceType)) {
      errors.push({ code: 'DOC_SOURCE_TYPE_INVALID', detail: doc.docKey + ' ' + doc.sourceType });
    }
    if (!Array.isArray(doc.sourceUrls)) {
      errors.push({ code: 'DOC_SOURCE_URLS_INVALID', detail: doc.docKey });
    } else if (doc.sourceType === 'simulated') {
      if (doc.sourceUrls.length) errors.push({ code: 'SIMULATED_HAS_SOURCE_URL', detail: doc.docKey });
      if (doc.simulatedDisclaimer !== true) errors.push({ code: 'SIMULATED_NO_DISCLAIMER', detail: doc.docKey });
      if (doc.publisher !== 'simulated') errors.push({ code: 'SIMULATED_PUBLISHER_INVALID', detail: doc.docKey });
    } else if (doc.sourceType?.startsWith('public')) {
      if (!doc.sourceUrls.length) errors.push({ code: 'PUBLIC_MISSING_SOURCE_URL', detail: doc.docKey });
      if (!isFilled(doc.collectedAt) || doc.collectedAt === 'unknown') {
        errors.push({ code: 'PUBLIC_MISSING_COLLECTED_AT', detail: doc.docKey });
      }
      if (doc.simulatedDisclaimer === true) errors.push({ code: 'PUBLIC_MARKED_SIMULATED', detail: doc.docKey });
    }
    for (const field of ['publishedAt', 'effectiveFrom', 'effectiveTo', 'collectedAt']) {
      if (!isFilled(doc[field])) errors.push({ code: 'DOC_DATE_EMPTY', detail: doc.docKey + '.' + field + ' 必须填日期或 unknown' });
    }
    if (!['current', 'historical'].includes(doc.lifecycle)) {
      errors.push({ code: 'DOC_LIFECYCLE_INVALID', detail: doc.docKey });
    }
    if (!SHA256.test(doc.sha256 ?? '')) errors.push({ code: 'DOC_HASH_INVALID', detail: doc.docKey });
    const text = docs.get(doc.docKey);
    if (text === undefined) {
      errors.push({ code: 'DOC_FILE_MISSING', detail: doc.docKey + ' -> ' + doc.path });
    } else {
      if (sha256(text) !== doc.sha256) errors.push({ code: 'DOC_HASH_MISMATCH', detail: doc.docKey });
      const head = text.split('\n').slice(0, 8).join(' ');
      const hasSimulatedWord = /(虚构|模拟|不代表)/.test(head);
      const hasContextWord = /(政策|制度|演示|业务)/.test(head);
      if (doc.sourceType === 'simulated' && doc.disclaimerInDocument === true && !(hasSimulatedWord && hasContextWord)) {
        errors.push({ code: 'SIMULATED_DISCLAIMER_TEXT_MISSING', detail: doc.docKey + ' 正文前 8 行缺少虚构/模拟声明' });
      }
      if (doc.sourceType === 'simulated' && doc.disclaimerInDocument === false && !isFilled(doc.notes)) {
        errors.push({ code: 'SIMULATED_DISCLAIMER_UNTRACKED', detail: doc.docKey + ' 正文无声明时必须在 notes 说明由谁承担模拟标志' });
      }
    }
  }

  const evidenceById = new Map();
  for (const [index, item] of evidence.entries()) {
    const label = 'evidence[' + index + ']';
    requireFields(errors, 'EVIDENCE_FIELD', label, item, ['evidenceId', 'docKey', 'versionLabel', 'sectionPath',
      'lineStart', 'lineEnd', 'excerptSha256', 'excerpt', 'factSummary']);
    if (!EVIDENCE_ID.test(item.evidenceId ?? '')) errors.push({ code: 'EVIDENCE_ID_INVALID', detail: label });
    if (evidenceById.has(item.evidenceId)) errors.push({ code: 'EVIDENCE_ID_DUPLICATE', detail: item.evidenceId });
    else evidenceById.set(item.evidenceId, item);
    const doc = docByKey.get(item.docKey);
    if (!doc) {
      errors.push({ code: 'EVIDENCE_DOC_UNKNOWN', detail: item.evidenceId + ' -> ' + item.docKey });
      continue;
    }
    if (item.versionLabel !== doc.versionLabel) {
      errors.push({ code: 'EVIDENCE_VERSION_MISMATCH', detail: item.evidenceId + ' ' + item.versionLabel + ' != ' + doc.versionLabel });
    }
    if (!Array.isArray(item.sectionPath) || !item.sectionPath.length) {
      errors.push({ code: 'EVIDENCE_SECTION_EMPTY', detail: item.evidenceId });
    }
    if (!isInt(item.lineStart) || !isInt(item.lineEnd) || item.lineStart < 1 || item.lineEnd < item.lineStart) {
      errors.push({ code: 'EVIDENCE_RANGE_INVALID', detail: item.evidenceId + ' ' + item.lineStart + '-' + item.lineEnd });
      continue;
    }
    const text = docs.get(item.docKey);
    if (text === undefined) continue;
    const total = text.split('\n').length;
    if (item.lineEnd > total) {
      errors.push({ code: 'EVIDENCE_RANGE_OUT_OF_FILE', detail: item.evidenceId + ' lineEnd ' + item.lineEnd + ' > ' + total });
      continue;
    }
    if (excerptHash(text, item.lineStart, item.lineEnd) !== item.excerptSha256) {
      errors.push({ code: 'EVIDENCE_HASH_MISMATCH', detail: item.evidenceId });
    }
  }

  const caseById = new Map();
  for (const [index, item] of cases.entries()) {
    const label = 'case[' + index + '] ' + (item?.id ?? '');
    requireFields(errors, 'CASE_FIELD', label, item, ['id', 'question', 'spaceKey', 'answerable',
      'referenceFacts', 'evidenceIds', 'docKeys', 'tags', 'split', 'source', 'annotationRevision']);
    if (!CASE_ID.test(item.id ?? '')) errors.push({ code: 'CASE_ID_INVALID', detail: label });
    if (caseById.has(item.id)) errors.push({ code: 'CASE_ID_DUPLICATE', detail: item.id });
    else caseById.set(item.id, item);
    if (!['dev', 'holdout'].includes(item.split)) errors.push({ code: 'CASE_SPLIT_INVALID', detail: label });
    if (!CASE_SOURCES.includes(item.source)) errors.push({ code: 'CASE_SOURCE_INVALID', detail: label });
    if (!isInt(item.annotationRevision) || item.annotationRevision < 1) {
      errors.push({ code: 'CASE_REVISION_INVALID', detail: label });
    }
    const tags = Array.isArray(item.tags) ? item.tags : [];
    if (!tags.length) errors.push({ code: 'CASE_TAGS_EMPTY', detail: label });
    for (const tag of tags) if (!TAGS.includes(tag)) errors.push({ code: 'CASE_TAG_UNKNOWN', detail: label + ' ' + tag });
    const evidenceIds = Array.isArray(item.evidenceIds) ? item.evidenceIds : [];
    const docKeys = Array.isArray(item.docKeys) ? item.docKeys : [];
    if (item.answerable === true) {
      if (!evidenceIds.length) errors.push({ code: 'ANSWERABLE_WITHOUT_EVIDENCE', detail: label });
      if (!docKeys.length) errors.push({ code: 'ANSWERABLE_WITHOUT_DOC', detail: label });
      if (!Array.isArray(item.referenceFacts) || !item.referenceFacts.length) {
        errors.push({ code: 'ANSWERABLE_WITHOUT_REFERENCE_FACT', detail: label });
      }
      if ('expectedRefusalReason' in item && item.expectedRefusalReason !== undefined) {
        errors.push({ code: 'ANSWERABLE_HAS_REFUSAL_REASON', detail: label });
      }
      if (tags.includes('no-answer')) errors.push({ code: 'ANSWERABLE_TAGGED_NO_ANSWER', detail: label });
    } else if (item.answerable === false) {
      if (evidenceIds.length) errors.push({ code: 'REFUSAL_WITH_EVIDENCE', detail: label });
      if (docKeys.length) errors.push({ code: 'REFUSAL_WITH_DOC', detail: label });
      if (!REFUSAL_REASONS.includes(item.expectedRefusalReason)) {
        errors.push({ code: 'REFUSAL_REASON_MISSING', detail: label });
      }
      if (!tags.includes('no-answer')) errors.push({ code: 'REFUSAL_WITHOUT_TAG', detail: label });
    } else {
      errors.push({ code: 'ANSWERABLE_NOT_BOOLEAN', detail: label });
    }
    for (const evidenceId of evidenceIds) {
      const item2 = evidenceById.get(evidenceId);
      if (!item2) {
        errors.push({ code: 'EVIDENCE_REF_UNKNOWN', detail: label + ' -> ' + evidenceId });
        continue;
      }
      if (!docKeys.includes(item2.docKey)) errors.push({ code: 'EVIDENCE_DOC_NOT_IN_CASE', detail: label + ' -> ' + evidenceId });
    }
    if (tags.includes('multi-hop') && evidenceIds.length < 2) {
      errors.push({ code: 'MULTI_HOP_SINGLE_EVIDENCE', detail: label });
    }
    if (tags.includes('multi-turn') && !(Array.isArray(item.turns) && item.turns.length >= 2)) {
      errors.push({ code: 'MULTI_TURN_WITHOUT_TURNS', detail: label });
    }
    if (Array.isArray(item.turns) && item.turns.length && item.question !== item.turns[0]) {
      errors.push({ code: 'MULTI_TURN_QUESTION_MISMATCH', detail: label });
    }
    for (const docKey of docKeys) if (!docByKey.has(docKey)) errors.push({ code: 'CASE_DOC_UNKNOWN', detail: label + ' -> ' + docKey });
  }

  const qrelsByQuery = new Map();
  for (const [index, entry] of qrels.entries()) {
    const label = 'qrels[' + index + ']';
    requireFields(errors, 'QRELS_FIELD', label, entry, ['queryId', 'evidenceId', 'grade']);
    if (!isInt(entry.grade) || entry.grade < 0 || entry.grade > 3) {
      errors.push({ code: 'QRELS_GRADE_INVALID', detail: label + ' ' + entry.grade });
    }
    const item = caseById.get(entry.queryId);
    if (!item) errors.push({ code: 'QRELS_QUERY_UNKNOWN', detail: label + ' -> ' + entry.queryId });
    if (!evidenceById.has(entry.evidenceId)) errors.push({ code: 'QRELS_EVIDENCE_UNKNOWN', detail: label + ' -> ' + entry.evidenceId });
    if (item && Array.isArray(item.evidenceIds) && !item.evidenceIds.includes(entry.evidenceId)) {
      errors.push({ code: 'QRELS_EVIDENCE_NOT_IN_CASE', detail: label + ' -> ' + entry.evidenceId });
    }
    if (item?.answerable === true) {
      const list = qrelsByQuery.get(entry.queryId) ?? [];
      list.push(entry);
      qrelsByQuery.set(entry.queryId, list);
    }
  }
  for (const item of cases) {
    if (item.answerable !== true) continue;
    const list = qrelsByQuery.get(item.id) ?? [];
    if (!list.some((entry) => entry.grade >= 2)) {
      errors.push({ code: 'QRELS_NO_RELEVANT_GRADE', detail: item.id + ' 缺少 grade>=2 的 qrels' });
    }
  }

  if (split) {
    requireFields(errors, 'SPLIT_FIELD', 'split-manifest', split, ['schemaVersion', 'datasetVersion', 'families', 'holdoutAccess']);
    if (protocol?.datasetVersion && split.datasetVersion !== protocol.datasetVersion) {
      errors.push({ code: 'DATASET_VERSION_MISMATCH', detail: 'split ' + split.datasetVersion + ' != protocol ' + protocol.datasetVersion });
    }
    const familySplit = new Map();
    for (const entry of split.families ?? []) {
      for (const docKey of entry.docKeys ?? []) {
        if (!docByKey.has(docKey)) errors.push({ code: 'SPLIT_DOC_UNKNOWN', detail: docKey });
        const doc = docByKey.get(docKey);
        if (doc && familySplit.has(doc.family) && familySplit.get(doc.family) !== entry.split) {
          errors.push({ code: 'FAMILY_SPLIT_CONFLICT', detail: doc.family });
        }
        if (doc && doc.family !== entry.family) {
          errors.push({ code: 'SPLIT_FAMILY_MISMATCH', detail: docKey + ' family ' + doc.family + ' != ' + entry.family });
        }
        familySplit.set(entry.family, entry.split);
      }
    }
    for (const doc of documents) {
      if (!familySplit.has(doc.family)) errors.push({ code: 'FAMILY_SPLIT_MISSING', detail: doc.family });
    }
    for (const item of cases) {
      for (const docKey of item.docKeys ?? []) {
        const doc = docByKey.get(docKey);
        if (!doc) continue;
        const splitOfDoc = familySplit.get(doc.family);
        if (splitOfDoc && splitOfDoc !== item.split) {
          errors.push({ code: 'CASE_SPLIT_MISMATCH', detail: item.id + ' ' + item.split + ' 但 ' + doc.family + ' 属于 ' + splitOfDoc });
        }
      }
    }
    const devCases = cases.filter((item) => item.split === 'dev');
    const holdoutCases = cases.filter((item) => item.split === 'holdout');
    for (const left of devCases) {
      for (const right of holdoutCases) {
        const similarity = trigramJaccard(normalizeQuestion(left.question), normalizeQuestion(right.question));
        if (similarity >= 0.8) {
          errors.push({ code: 'SPLIT_NEAR_DUPLICATE', detail: left.id + ' ~ ' + right.id + ' jaccard=' + similarity.toFixed(2) });
        }
      }
    }
    const access = split.holdoutAccess ?? {};
    if (access.frozen === true) {
      if (!isFilled(access.frozenAt) || access.frozenAt === 'unknown') {
        errors.push({ code: 'HOLDOUT_FROZEN_AT_MISSING', detail: 'frozen=true 必须记录 frozenAt' });
      }
      if (!SHA256.test(access.devSha256 ?? '') || !SHA256.test(access.holdoutSha256 ?? '')) {
        errors.push({ code: 'HOLDOUT_HASH_MISSING', detail: '冻结时必须记录 dev/holdout 文件 hash' });
      }
    }
  } else {
    errors.push({ code: 'SPLIT_MISSING', detail: '缺少 split-manifest' });
  }

  if (protocol) {
    requireFields(errors, 'PROTOCOL_FIELD', 'protocol', protocol, ['schemaVersion', 'protocolVersion', 'datasetVersion', 'k', 'metrics', 'spaces']);
    if (protocol.protocolVersion !== 's1-metrics-v1') {
      errors.push({ code: 'PROTOCOL_VERSION_UNKNOWN', detail: String(protocol.protocolVersion) });
    }
    if (protocol.k !== 5) errors.push({ code: 'PROTOCOL_K_INVALID', detail: String(protocol.k) });
    for (const metric of ['recall', 'precision', 'mrr', 'ndcg', 'hitAt5', 'p95']) {
      if (!isFilled(protocol.metrics?.[metric])) errors.push({ code: 'PROTOCOL_METRIC_MISSING', detail: metric });
    }
    for (const [spaceKey, space] of Object.entries(protocol.spaces ?? {})) {
      if (!isFilled(space?.spaceName)) errors.push({ code: 'SPACE_NAME_MISSING', detail: spaceKey });
      for (const docKey of space?.seedDocKeys ?? []) {
        if (!docByKey.has(docKey)) errors.push({ code: 'SPACE_DOC_UNKNOWN', detail: spaceKey + ' -> ' + docKey });
      }
    }
    for (const item of cases) {
      if (!(item.spaceKey in (protocol.spaces ?? {}))) {
        errors.push({ code: 'CASE_SPACE_UNKNOWN', detail: item.id + ' -> ' + item.spaceKey });
      } else {
        const space = protocol.spaces[item.spaceKey];
        for (const docKey of item.docKeys ?? []) {
          if (!space.seedDocKeys.includes(docKey)) {
            errors.push({ code: 'CASE_DOC_NOT_SEEDED', detail: item.id + ' -> ' + docKey });
          }
        }
      }
    }
  } else {
    errors.push({ code: 'PROTOCOL_MISSING', detail: '缺少 protocol.json' });
  }

  return { errors, warnings };
}

// ---------------------------------------------------------------- 正常模式

function loadBundle() {
  const manifest = readJson(path.join(root, DATA_DIR, 'corpus-manifest.json'));
  const protocol = readJson(path.join(root, EVAL_DIR, 'protocol.json'));
  const split = readJson(path.join(root, EVAL_DIR, 'split-manifest.json'));
  const evidence = readJsonl(path.join(root, EVAL_DIR, 'evidence.jsonl'));
  const dev = readJsonl(path.join(root, EVAL_DIR, 'dev.jsonl'));
  const holdout = readJsonl(path.join(root, EVAL_DIR, 'holdout.jsonl'));
  const qrels = readJsonl(path.join(root, EVAL_DIR, 'qrels.jsonl'));
  const cases = [...dev, ...holdout];
  const docs = new Map();
  for (const doc of manifest.documents ?? []) {
    const file = path.join(root, doc.path);
    if (fs.existsSync(file)) docs.set(doc.docKey, readText(file));
  }
  const fileHashes = {
    dev: fileSha256(path.join(root, EVAL_DIR, 'dev.jsonl')),
    holdout: fileSha256(path.join(root, EVAL_DIR, 'holdout.jsonl')),
  };
  if (split?.holdoutAccess?.frozen === true) {
    if (split.holdoutAccess.devSha256 !== fileHashes.dev) {
      (split._errors ??= []).push({ code: 'HOLDOUT_DEV_HASH_STALE', detail: 'dev.jsonl 与冻结 hash 不一致' });
    }
    if (split.holdoutAccess.holdoutSha256 !== fileHashes.holdout) {
      (split._errors ??= []).push({ code: 'HOLDOUT_FILE_HASH_STALE', detail: 'holdout.jsonl 与冻结 hash 不一致' });
    }
  }
  return { manifest, protocol, split, evidence, cases, qrels, docs, fileHashes };
}

// ---------------------------------------------------------------- 自测模式

function applyMutation(target, mutation) {
  const segments = mutation.path.split('.');
  let cursor = target;
  for (const segment of segments.slice(0, -1)) cursor = cursor[segment];
  const last = segments.at(-1);
  if (mutation.op === 'delete') {
    if (Array.isArray(cursor)) cursor.splice(Number(last), 1);
    else delete cursor[last];
  } else if (mutation.op === 'append') {
    cursor[last].push(mutation.value);
  } else {
    if (Array.isArray(cursor)) cursor[Number(last)] = mutation.value;
    else cursor[last] = mutation.value;
  }
}

function loadBaseBundle() {
  const base = path.join(root, SCHEMA_NEGATIVE_DIR, 'base');
  const manifest = readJson(path.join(base, 'corpus-manifest.json'));
  const bundle = {
    manifest,
    protocol: readJson(path.join(base, 'protocol.json')),
    split: readJson(path.join(base, 'split-manifest.json')),
    evidence: readJsonl(path.join(base, 'evidence.jsonl')),
    cases: [...readJsonl(path.join(base, 'dev.jsonl')), ...readJsonl(path.join(base, 'holdout.jsonl'))],
    qrels: readJsonl(path.join(base, 'qrels.jsonl')),
    docs: {},
  };
  for (const doc of manifest.documents) {
    bundle.docs[doc.docKey] = readText(path.join(root, doc.path));
  }
  return bundle;
}

function runSelfTest() {
  const fixtures = readJson(path.join(root, SCHEMA_NEGATIVE_DIR, 'fixtures.json'));
  const results = [];
  const baseline = validateBundle(loadBaseBundle());
  results.push({ name: 'base', expect: null, ok: baseline.errors.length === 0, errors: baseline.errors });
  for (const fixture of fixtures) {
    const bundle = structuredClone(loadBaseBundle());
    for (const mutation of fixture.mutate ?? []) applyMutation(bundle, mutation);
    const { errors } = validateBundle(bundle);
    const hit = errors.some((error) => error.code === fixture.expect);
    results.push({
      name: fixture.name,
      expect: fixture.expect,
      ok: hit,
      actual: errors.map((error) => error.code),
    });
  }
  const failed = results.filter((result) => !result.ok);
  console.log(JSON.stringify({ mode: 'self-test', fixtures: results.length, failed: failed.length, results }, null, 2));
  if (failed.length) process.exitCode = 1;
}

// ---------------------------------------------------------------- 入口

if (selfTest) {
  runSelfTest();
} else {
  const bundle = loadBundle();
  const { errors, warnings } = validateBundle(bundle);
  for (const error of bundle.split?._errors ?? []) errors.push(error);
  const report = {
    at: new Date().toISOString(),
    protocolVersion: bundle.protocol?.protocolVersion,
    datasetVersion: bundle.protocol?.datasetVersion,
    counts: {
      documents: bundle.manifest?.documents?.length ?? 0,
      evidence: bundle.evidence.length,
      cases: bundle.cases.length,
      dev: bundle.cases.filter((item) => item.split === 'dev').length,
      holdout: bundle.cases.filter((item) => item.split === 'holdout').length,
      qrels: bundle.qrels.length,
    },
    errors,
    warnings,
  };
  console.log(JSON.stringify(report, null, 2));
  if (errors.length) process.exitCode = 1;
}
