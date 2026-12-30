#!/usr/bin/env node
/**
 * `check-approval-definition-snapshot.mjs` 负向夹具：合成正例绿、逐条注入
 * 违规红、真实仓面绿。
 *   node scripts/check-approval-definition-snapshot.test.mjs
 */
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { FILES, problemsInSources } from './check-approval-definition-snapshot.mjs';

const TAG = '[check-approval-definition-snapshot.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

const GOOD = {
  service: `
public class ApprovalWorkflowService {
  public void start() {
    String definitionSnapshotJson = encodeDefinitionSnapshot(def, nodes);
    locked.setDefinitionSnapshotJson(definitionSnapshotJson);
    instanceRepository.update(null, Wrappers.lambdaUpdate()
        .set(ApprovalInstance::getDefinitionSnapshotJson, definitionSnapshotJson));
    instance.setDefinitionSnapshotJson(definitionSnapshotJson);
  }
  public boolean restartAfterApproved() {
    String definitionSnapshotJson = encodeDefinitionSnapshot(def, nodes);
    locked.setDefinitionSnapshotJson(definitionSnapshotJson);
    instanceRepository.update(null, Wrappers.lambdaUpdate()
        .set(ApprovalInstance::getDefinitionSnapshotJson, definitionSnapshotJson));
    return true;
  }
  public ApprovalDefinitionDto updateDefinition(Long operatorId, Long defId, Object req) {
    long legacyInFlight = instanceRepository.countPendingWithoutSnapshotByDefId(defId);
    if (legacyInFlight > 0) {
      throw new RuntimeException();
    }
    definitionRepository.updateById(def);
    replaceNodes(defId, req);
    return null;
  }
  private boolean isNoSelfApprovalEnabled(ApprovalInstance instance) {
    DefinitionSnapshot snapshot = snapshotOf(instance);
    if (snapshot != null) {
      return Boolean.TRUE.equals(snapshot.noSelfApproval());
    }
    ApprovalDefinition def = definitionRepository.selectById(instance.getDefId());
    return def != null;
  }
  private DefinitionSnapshot snapshotOf(ApprovalInstance instance) {
    if (instance == null || instance.getDefinitionSnapshotJson() == null) {
      return null;
    }
    DefinitionSnapshot snapshot = decodeDefinitionSnapshot(instance.getDefinitionSnapshotJson());
    if (!instance.getBizType().equals(snapshot.bizType())) {
      throw new RuntimeException();
    }
    return snapshot;
  }
  private List<ApprovalNode> nodesForInstance(ApprovalInstance instance) {
    DefinitionSnapshot snapshot = snapshotOf(instance);
    if (snapshot == null) {
      return nodeRepository.findByDefIdOrderBySeqAsc(instance.getDefId());
    }
    if (snapshot.nodes() == null || snapshot.nodes().isEmpty()) {
      throw new RuntimeException();
    }
    return snapshot.nodes();
  }
}
`,
  instance: `
public class ApprovalInstance {
  private Long instanceId;
  private String definitionSnapshotJson;
}
`
};

assert(problemsInSources(GOOD).length === 0, `合成正例应绿：${problemsInSources(GOOD)}`);
assert(
  problemsInSources({
    service: GOOD.service.replaceAll('\n', '\r\n'),
    instance: GOOD.instance.replaceAll('\n', '\r\n')
  }).length === 0,
  'CRLF 正例应绿（入口归一）'
);
assert(problemsInSources({}).length > 0, '缺源码必须红（fail-closed）');
// 委托壳重载在实现重载之前：锚点须落带 amountCents 的实现，不得误判委托壳不落快照。
assert(
  problemsInSources({
    ...GOOD,
    service: GOOD.service.replace(
      'public void start() {',
      'public void start(String bizType) { start(bizType, null); }\n' +
        '  public void start(String bizType, Long amountCents) {'
    )
  }).length === 0,
  'start 委托壳 + 金额实现重载应绿（锚点落实现）'
);

const mutations = [
  [
    '实体快照字段被删',
    { ...GOOD, instance: GOOD.instance.replace('private String definitionSnapshotJson;', '') },
    /definitionSnapshotJson 字段/
  ],
  [
    '重开不落快照',
    {
      ...GOOD,
      service: GOOD.service.replace(
        'public boolean restartAfterApproved() {\n    String definitionSnapshotJson = encodeDefinitionSnapshot(def, nodes);',
        'public boolean restartAfterApproved() {\n    String definitionSnapshotJson = null;'
      )
    },
    /encodeDefinitionSnapshot/
  ],
  [
    '在途推进重读现行节点',
    {
      ...GOOD,
      service: GOOD.service.replace(
        'return snapshot.nodes();',
        'return nodeRepository.findByDefIdOrderBySeqAsc(instance.getDefId());'
      )
    },
    /snapshot\.nodes/
  ],
  [
    '禁自审不读快照',
    {
      ...GOOD,
      service: GOOD.service.replace('snapshot.noSelfApproval()', 'def.getNoSelfApproval()')
    },
    /noSelfApproval/
  ],
  [
    '热改无快照在途不拦截',
    {
      ...GOOD,
      service: GOOD.service.replace(
        'countPendingWithoutSnapshotByDefId(defId)',
        'countPendingByDefId(defId)'
      )
    },
    /countPendingWithoutSnapshotByDefId/
  ],
  [
    '快照损坏静默回退',
    {
      ...GOOD,
      service: GOOD.service.replace(
        'if (snapshot.nodes() == null || snapshot.nodes().isEmpty()) {\n      throw new RuntimeException();\n    }',
        'if (snapshot.nodes() == null || snapshot.nodes().isEmpty()) {\n      return nodeRepository.findByDefIdOrderBySeqAsc(instance.getDefId());\n    }'
      )
    },
    /节点为空抛错/
  ],
  [
    '死代码 helper 凑 encode 计数（子串假绿）',
    {
      ...GOOD,
      service:
        GOOD.service.replace(
          'public void start() {\n    String definitionSnapshotJson = encodeDefinitionSnapshot(def, nodes);',
          'public void start() {\n    String definitionSnapshotJson = deadHelper();'
        ) +
        '\nclass DeadHelper { String deadHelper() { return encodeDefinitionSnapshot(def, nodes); } }\n'
    },
    /start 方法体内未 encode/
  ],
  [
    'legacyInFlight 判定了不 throw（2026-12-30 语义补）',
    {
      ...GOOD,
      service: GOOD.service.replace(
        'if (legacyInFlight > 0) {\n      throw new RuntimeException();\n    }',
        'if (legacyInFlight > 0) {\n      System.out.println(legacyInFlight);\n    }'
      )
    },
    /无 throw/
  ],
  [
    'snapshotOf 解码后 return null 不回传',
    {
      ...GOOD,
      service: GOOD.service.replace('    return snapshot;\n  }', '    return null;\n  }')
    },
    /未 return snapshot/
  ],
  [
    'nodesForInstance 无条件先 return 现行节点（快照分支死代码）',
    {
      ...GOOD,
      service: GOOD.service.replace(
        'DefinitionSnapshot snapshot = snapshotOf(instance);\n    if (snapshot == null) {',
        'DefinitionSnapshot snapshot = snapshotOf(instance);\n' +
          '    if (snapshot != null) { return nodeRepository.findByDefIdOrderBySeqAsc(instance.getDefId()); }\n' +
          '    if (snapshot == null) {'
      )
    },
    /无条件先 return 现行节点/
  ]
];
for (const [name, mutated, expect] of mutations) {
  const problems = problemsInSources(mutated);
  assert(problems.length > 0, `注入「${name}」必须红`);
  assert(
    problems.some((p) => expect.test(p)),
    `注入「${name}」须因预期原因红，实际：${problems.join('；')}`
  );
}

// 真实仓面必须绿（现存违规不放宽）。
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const real = {};
for (const [k, rel] of Object.entries(FILES)) {
  real[k] = readFileSync(join(ROOT, rel), 'utf8');
  assert(real[k].length > 200, `真实 ${rel} 过小（扫描面塌陷）`);
}
assert(problemsInSources(real).length === 0, `真实仓面应绿：${problemsInSources(real).join('；')}`);

console.log(`${TAG} OK：${checks} 项断言全过`);
