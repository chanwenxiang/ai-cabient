import { describe, expect, it } from 'vitest';
import devopsSource from './DevOpsHubView.vue?raw';
import observabilitySource from './ObservabilityView.vue?raw';

/**
 * DevOps/日志中心文案门禁（2026-12-27）：后台不得展示默认口令、本机脚本、
 * 仓库路径或本机地址；远程不可达须标注未配置/仅内网；空/失败态齐全。
 * 禁止串用拼接构造，避免门禁文件自身成为泄漏源。
 */
const banned = [
  'admin' + '/' + 'admin',
  'docker' + '-up',
  'observability' + '.ps1',
  'docs' + '/',
  '127' + '.0.0.1:13100',
  'docker' + ' logs',
  'ERROR' + ' 计数',
  'localhost' + ':9090'
];

describe('DevOps copy guard', () => {
  it('no default credential / local script / repo path / local address in either view', () => {
    for (const s of banned) {
      expect(devopsSource).not.toContain(s);
      expect(observabilitySource).not.toContain(s);
    }
  });

  it('devops hub has failure and empty states, unknown tool gets Chinese fallback', () => {
    expect(devopsSource).toContain('运维工具信息加载失败');
    expect(devopsSource).toContain('暂无运维工具');
    expect(devopsSource).toContain("'其它运维工具'");
    expect(devopsSource).not.toContain('NAME_ZH[tool.id] || tool.name');
  });

  it('remote-unreachable tools are labelled and prometheus has no local fallback', () => {
    expect(devopsSource).toContain('未配置远程入口（仅内网可达）');
    expect(devopsSource).toContain('toolUrlReachable');
    expect(devopsSource).toContain(':disabled="!prometheusUrl"');
  });

  it('grafana entry mismatch is explained instead of silent redirect confusion', () => {
    expect(devopsSource).toContain('看板区显示后台首页');
    expect(observabilitySource).toContain('看板区显示后台首页');
  });

  it('log center mounts a single iframe and uses Chinese board labels', () => {
    expect(observabilitySource).not.toContain('v-for="b in boards"\n            v-show');
    expect(observabilitySource).toContain(':src="activeBoardMeta.kioskUrl"');
    expect(observabilitySource).toContain("'错误计数'");
  });
});
