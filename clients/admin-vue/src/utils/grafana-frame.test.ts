import { describe, expect, it } from 'vitest';
import { classifyGrafanaFrame, grafanaFrameMessage } from './grafana-frame';

describe('classifyGrafanaFrame', () => {
  it('normal grafana board is ok', () => {
    expect(
      classifyGrafanaFrame({
        pathname: '/devops/grafana/d/ai-cabinet-overview/',
        title: 'Grafana',
        hasGrafanaRoot: true,
        bodyBlank: false
      })
    ).toBe('ok');
  });

  it('falling back to admin SPA is not ok', () => {
    expect(
      classifyGrafanaFrame({
        pathname: '/admin/',
        title: '运营后台',
        hasGrafanaRoot: false,
        bodyBlank: false
      })
    ).toBe('admin-fallback');
  });

  it('grafana login page is login, not a board', () => {
    expect(
      classifyGrafanaFrame({
        pathname: '/devops/grafana/login',
        title: 'Grafana',
        hasGrafanaRoot: true,
        bodyBlank: false
      })
    ).toBe('login');
  });

  it('blank body and cross-origin are distinguished', () => {
    expect(
      classifyGrafanaFrame({
        pathname: '/devops/grafana/d/x/',
        title: '',
        hasGrafanaRoot: false,
        bodyBlank: true
      })
    ).toBe('blank');
    expect(
      classifyGrafanaFrame({ pathname: null, title: null, hasGrafanaRoot: false, bodyBlank: false })
    ).toBe('unknown');
  });

  it('failure states have operator-facing messages', () => {
    expect(grafanaFrameMessage('timeout')).toContain('超时');
    expect(grafanaFrameMessage('admin-fallback')).toContain('未生效');
    expect(grafanaFrameMessage('ok')).toBe('');
  });
});
