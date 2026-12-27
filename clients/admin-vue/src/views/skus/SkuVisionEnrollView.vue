<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >识别入驻<HelpTip
                content="识别在将邑端侧，云端不做识别。现行流程：① 商品管理挂接/建档（把平台商品 与将邑商品关联；建档≠挂接，已有生效挂接先解挂）② 商户小程序手机采集并等待将邑审图（已有识别资料直接可补货、免采集）③ 设备详情「同步上架到将邑」提交该层最终库存，等云端识别参数下发就绪 ④ 上架后柜内采集为可选增强 ⑤ 拿一件实测确认。管理后台上传的商品图仅展示，不参与识别。"
                aria-label="采集说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button v-if="canAccessPath('/skus')" @click="goPath('/skus')">商品管理</el-button>
          <el-button
            v-if="canAccessPath('/jiangyi-products')"
            type="primary"
            @click="goPath('/jiangyi-products')"
            >将邑商品</el-button
          >
        </div>
      </div>
    </template>

    <VisionFlowSteps :active="1" />

    <InlineNotice
      type="info"
      :closable="false"
      show-icon
      title="以下为流程说明，不代表某个商品或柜机已完成对应步骤"
      description="具体进度请按条码在「将邑商品」查状态、或到设备详情核对；上方数字面板为全站汇总。"
      style="margin-top: var(--space-3)"
    />
    <el-steps class="jy-steps" direction="vertical" :active="0" space="72px">
      <el-step v-for="step in steps" :key="step.title" :title="step.title" status="wait">
        <template #description>
          <div class="jy-step-body">
            <div class="jy-step-desc">{{ step.desc }}</div>
            <ul class="jy-step-points">
              <li v-for="p in step.points" :key="p">{{ p }}</li>
            </ul>
            <div v-if="step.action" class="jy-step-action">
              <el-button
                v-if="step.action.path && canAccessPath(step.action.path)"
                size="small"
                :type="step.action.primary ? 'primary' : 'default'"
                @click="goPath(step.action.path)"
              >
                {{ step.action.label }}
              </el-button>
              <span v-if="step.action.hint" class="jy-step-hint">{{ step.action.hint }}</span>
            </div>
          </div>
        </template>
      </el-step>
    </el-steps>

    <div class="jy-faq-help">
      <span>常见问题</span>
      <HelpTip
        content="按条码查询到的商品状态决定下一步：可补货（免采集）说明已有识别资料，直接去补货上架；待手机采集或已驳回，到商户小程序「商品采集」页拍摄提交；手机图审核中等待结果；审核通过、可补货后到设备详情「同步上架到将邑」提交该层最终库存。提交后识别参数由云端自动生成并下发，进度显示就绪即可识别售卖。柜内采集是上架后的可选增强，不替代手机采集。"
        aria-label="常见问题"
      />
    </div>
  </el-card>
</template>

<script setup lang="ts">
import InlineNotice from '@/components/InlineNotice.vue';
import { useNavAccess } from '@/composables/useNavAccess';
import VisionFlowSteps from '@/components/vision/VisionFlowSteps.vue';
import HelpTip from '@/components/HelpTip.vue';

/**
 * 识别入驻（V16 商品特征识别）：本页是将邑识别体系入驻指引。
 * 管理动作分布在商品管理（挂接）、将邑商品（建档/状态/驳回原因）、设备将邑卡（补货上架/柜内采集）；
 * 手机采集在商户小程序完成。本页负责讲清链路与跳转，不重复承载管理功能。
 * 旧 69 类模型/识别映射复核已不是主流程，识别映射页仅作旧设备兜底排查。
 */

const { canAccessPath, goPath } = useNavAccess();

interface StepView {
  title: string;
  desc: string;
  points: string[];
  action?: { label: string; path?: string; hint?: string; primary?: boolean };
}

const steps: StepView[] = [
  {
    title: '① 商品挂接 / 建档（上新第一步）',
    desc: '把平台商品 与将邑商品关联：将邑库里已有的商品直接挂接；将邑库里没有的才新建档。建档与挂接是两步，建档不会自动挂接平台商品。',
    points: [
      '入口：商品管理 → 行操作「将邑挂接」；将邑库没有的同款可在弹窗里新建档并挂接',
      '已有生效挂接的 SKU 需先在「当前挂接」解挂，才能重新建档或换绑',
      '主图可选不传：留空由将邑按条码自动带出标准库资料；后台上传的商品图仅展示，不参与识别'
    ],
    action: { label: '去商品管理', path: '/skus', primary: true }
  },
  {
    title: '② 手机采集审核（上新第二步·仅库中没有识别资料的商品）',
    desc: '按条码查到的商品状态决定下一步：已有识别资料的可直接补货（免采集）；待手机采集或已驳回的，到商户小程序「商品采集」页按拍摄提示逐张拍实物照提交，由将邑审图。',
    points: [
      '可补货（免采集）：已有识别资料，直接进入第③步补货上架',
      '待手机采集 / 已驳回：商户小程序「商品采集」页逐张拍摄实物照提交；驳回按原因重拍',
      '手机图审核中：等待将邑审图；审核通过、可补货后进入第③步',
      '「将邑商品」页可建档、批量刷新状态、看驳回原因；建档只建将邑商品，不会建立平台商品 挂接'
    ],
    action: { label: '去将邑商品', path: '/jiangyi-products', primary: true }
  },
  {
    title: '③ 补货上架与识别参数下发（上架）',
    desc: '在设备详情「补货上架 · 同步到将邑」提交该层最终库存，厂商受理后货进柜在售；提交后云端自动生成并下发识别参数，进度就绪即可识别售卖。',
    points: [
      '入口：设备详情 → 将邑卡 → 补货上架 →「同步上架到将邑」',
      '一次提交 = 该层最终库存，未列出的商品会被下架；清单只放行已就绪（可补货）商品',
      '需柜机在线；提交后看参数下发进度，显示就绪（ready=true）即完成'
    ],
    action: { label: '去设备详情', path: '/devices', primary: true }
  },
  {
    title: '④ 柜内采集（可选增强）',
    desc: '手机图审核通过并补货上架后，可到设备将邑卡「柜内采集」按需补拍柜内实景。它是上架后的可选增强，不替代手机采集。',
    points: [
      '入口：设备详情 → 将邑卡 →「柜内采集」',
      '仅已上架商品可发起；同一台柜同时只能有一个采集会话',
      '审核通过后识别参数自动更新，不影响已就绪商品的识别售卖'
    ],
    action: { label: '去设备详情', path: '/devices' }
  },
  {
    title: '⑤ 实测确认（确认能识别扣款）',
    desc: '到柜前拿一件商品，开门取货关门后确认：识别命中我们挂接的 SKU、订单按实付金额扣款，整条链路即打通。',
    points: [
      '识别由将邑端侧按商品特征完成，结算按挂接的 SKU 计价',
      '若未命中会转争议处理，先核对商品挂接与状态是否为就绪',
      '改库存或售价后不会自动重推，需重新提交一次「同步上架到将邑」'
    ]
  }
];
</script>

<style scoped>
.page-card-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--space-3);
  flex-wrap: wrap;
}
.page-card-head__meta {
  min-width: 0;
}
.page-card-head__title {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
}
.title {
  font-weight: 600;
  font-size: var(--admin-font-size-title);
}
.hint {
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
  line-height: 1.4;
}
.page-card-head__actions {
  display: flex;
  gap: var(--space-2);
  flex-wrap: wrap;
}
.jy-steps {
  margin-top: var(--space-5);
}
.jy-step-body {
  padding-bottom: var(--space-2);
}
.jy-step-desc {
  font-size: 13px;
  margin-bottom: var(--space-1);
}
.jy-step-points {
  margin: 0;
  padding-left: 18px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
  line-height: 1.8;
}
.jy-step-action {
  margin-top: 6px;
  display: flex;
  align-items: center;
  gap: 10px;
}
.jy-step-hint {
  font-size: 12px;
  color: var(--el-text-color-tertiary);
}
.jy-faq-help {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-top: var(--space-4);
  font-size: 13px;
  color: var(--el-text-color-secondary);
}
</style>
