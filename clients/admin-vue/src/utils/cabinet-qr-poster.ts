/**
 * 柜门「带样式贴码」合成器（Canvas）。
 *
 * 码面本身仍是后端 `/devices/{id}/qr.png` 的普通链接二维码（一码两用：微信 / 支付宝
 * 按 UA 分流），这里只负责在四周画流程说明、设备编号、支付标识，导出可直接打印的 PNG。
 *
 * 文案口径与消费者端帮助中心一致（`clients/consumer-mp/src/pages/help/help.vue`）：
 * 扫码 → 开通免密支付（或余额充足）开门 → 取货关门 → 系统识别扣款 → 有疑问在订单详情申诉。
 *
 * 客服电话**不写死**：由调用方从 `consumer.service_phone` 配置读入，未配置 / 读取失败
 * 时不印这一行（与 C 端「未配置整组不渲染」同口径），避免印出过期号码。
 *
 * 支付标识用**官方素材原样绘制**（等高、留安全距离、不改色不变形），素材来源：
 * - 微信支付：商户平台「品牌基础物料」资料包（pay.weixin.qq.com/material/brand_quick.shtml）
 *   内 `04微信支付logo源文件/线上RGB模式/微信支付中文标识RGB.psd` 的「左右结构绿色logo」图层组；
 * - 支付宝：开放平台「支付宝收银台视觉规范和素材」（opendocs.alipay.com/open/01b9bi）内的
 *   `支付宝logo-标准.png`。
 * 依据：《微信支付物料管理规范》第二章（须用官方完整标识、禁止拆分/变形、多品牌须同等尺寸）、
 * 《微信支付品牌设计规范 V2.0》（印刷高度 ≥6mm、不可侵入范围内不得排其它元素）。
 */

/** 画布宽（px）。二维码取 1024 = 后端 qr.png(512) 的整数 2 倍，最近邻放大保持码点锐利。 */
const W = 1200;
const QR_SIZE = 1024;
const OUTER_RADIUS = 56;
const PANEL_INSET = 40;
const PANEL_RADIUS = 40;
const PANEL_PAD_X = 48;
const PANEL_PAD_TOP = 56;
const PANEL_PAD_BOTTOM = 64;
const HEADER_H = 250;

const TITLE_SIZE = 92;
const DEVICE_SIZE = 56;
const HINT_SIZE = 44;
const STEP_TEXT_SIZE = 64;
const STEP_ICON_SIZE = 72;
const STEP_INDEX_D = 76;
const PILL_H = 148;
const PILL_GAP = 76;
const NOTE_SIZE = 40;
const NOTE_LINE_H = 60;
const NOTE_GAP = 14;
const NOTE_INDENT = 34;
/**
 * 支付标识行：两家官方标识等高绘制（多品牌物料须同等尺寸 / 视觉权重），
 * 高度 96px 在 8cm 宽打印下约 6.4mm，满足「印刷高度不小于 6mm」；
 * 标识之间与上下留 1 个标识高度的不可侵入范围。
 */
const PAY_MARK_H = 96;
const PAY_MARK_GAP = 96;
const PAY_ROW_PAD = 56;

/** 品牌青绿（admin main.css `--app-primary` 亮色档）。贴码是印刷品，固定色值不随主题漂移。 */
const BRAND = '#0f766e';
const WHITE = '#ffffff';
const INK = '#111827';
const INK_SOFT = '#374151';

const FONT =
  "'PingFang SC','Microsoft YaHei','Noto Sans SC','Source Han Sans SC',system-ui,sans-serif";

const TITLE = '商品购买流程';
const SCAN_HINT = '请用微信或支付宝扫码';

const STEPS = [
  { icon: 'scan', title: '扫码开门' },
  { icon: 'bag', title: '选购商品' },
  { icon: 'pay', title: '关柜结算' }
] as const;

const BASE_NOTES = [
  '首次使用需开通免密支付，或账户余额充足',
  '关门后自动识别扣款；有疑问可在订单详情申诉，审核通过后通常 24 小时内处理'
];

/** 折行时不允许出现在行首的标点（略微溢出比「，」独占行首好看）。 */
const NO_LINE_START = '，。；：、！？）】%';

export interface CabinetQrPosterOptions {
  deviceId: string;
  /** 普通链接二维码图片（`/devices/{id}/qr.png` 解码结果）。 */
  qrImage: CanvasImageSource;
  /** 官方支付标识素材（微信支付横版 / 支付宝标准版），原样等高绘制。 */
  payMarks: { wechat: HTMLImageElement; alipay: HTMLImageElement };
  /** `consumer.service_phone`；空串 / 未传 = 不印客服电话行。 */
  servicePhone?: string | null;
}

function setFont(ctx: CanvasRenderingContext2D, size: number, weight = 700) {
  ctx.font = `${weight} ${size}px ${FONT}`;
}

function roundRectPath(
  ctx: CanvasRenderingContext2D,
  x: number,
  y: number,
  w: number,
  h: number,
  r: number
) {
  const radius = Math.min(r, w / 2, h / 2);
  ctx.beginPath();
  ctx.moveTo(x + radius, y);
  ctx.arcTo(x + w, y, x + w, y + h, radius);
  ctx.arcTo(x + w, y + h, x, y + h, radius);
  ctx.arcTo(x, y + h, x, y, radius);
  ctx.arcTo(x, y, x + w, y, radius);
  ctx.closePath();
}

function wrapLines(ctx: CanvasRenderingContext2D, text: string, maxWidth: number): string[] {
  const lines: string[] = [];
  let line = '';
  for (const ch of text) {
    const next = line + ch;
    if (line && ctx.measureText(next).width > maxWidth && !NO_LINE_START.includes(ch)) {
      lines.push(line);
      line = ch;
    } else {
      line = next;
    }
  }
  if (line) lines.push(line);
  return lines;
}

/** 超宽时等比缩字号（deviceId 最长 64 位，56px 放不下就缩，别截断）。 */
function fitFontSize(
  ctx: CanvasRenderingContext2D,
  text: string,
  maxWidth: number,
  size: number,
  weight: number
): number {
  setFont(ctx, size, weight);
  const width = ctx.measureText(text).width;
  if (width <= maxWidth) return size;
  const fitted = Math.max(24, Math.floor((size * maxWidth) / width));
  setFont(ctx, fitted, weight);
  return fitted;
}

function drawStepIcon(
  ctx: CanvasRenderingContext2D,
  kind: (typeof STEPS)[number]['icon'],
  x: number,
  y: number
) {
  ctx.save();
  ctx.strokeStyle = WHITE;
  ctx.fillStyle = WHITE;
  ctx.lineWidth = 8;
  ctx.lineCap = 'round';
  ctx.lineJoin = 'round';
  const x1 = x + STEP_ICON_SIZE;
  const y1 = y + STEP_ICON_SIZE;
  const mid = y + STEP_ICON_SIZE / 2;
  if (kind === 'scan') {
    const arm = 22;
    ctx.beginPath();
    ctx.moveTo(x, y + arm);
    ctx.lineTo(x, y);
    ctx.lineTo(x + arm, y);
    ctx.moveTo(x1 - arm, y);
    ctx.lineTo(x1, y);
    ctx.lineTo(x1, y + arm);
    ctx.moveTo(x1, y1 - arm);
    ctx.lineTo(x1, y1);
    ctx.lineTo(x1 - arm, y1);
    ctx.moveTo(x + arm, y1);
    ctx.lineTo(x, y1);
    ctx.lineTo(x, y1 - arm);
    ctx.moveTo(x + 12, mid);
    ctx.lineTo(x1 - 12, mid);
    ctx.stroke();
  } else if (kind === 'bag') {
    roundRectPath(ctx, x + 8, y + 24, 56, 46, 10);
    ctx.stroke();
    ctx.beginPath();
    ctx.arc(x + STEP_ICON_SIZE / 2, y + 24, 14, Math.PI, Math.PI * 2);
    ctx.stroke();
  } else {
    ctx.beginPath();
    ctx.arc(x + STEP_ICON_SIZE / 2, mid, 32, 0, Math.PI * 2);
    ctx.stroke();
    setFont(ctx, 40, 800);
    ctx.textAlign = 'center';
    ctx.textBaseline = 'middle';
    ctx.fillText('¥', x + STEP_ICON_SIZE / 2, mid + 2);
  }
  ctx.restore();
}

function drawChevron(ctx: CanvasRenderingContext2D, cx: number, cy: number) {
  ctx.save();
  ctx.strokeStyle = BRAND;
  ctx.lineWidth = 10;
  ctx.lineCap = 'round';
  ctx.lineJoin = 'round';
  ctx.beginPath();
  ctx.moveTo(cx - 30, cy - 13);
  ctx.lineTo(cx, cy + 13);
  ctx.lineTo(cx + 30, cy - 13);
  ctx.stroke();
  ctx.restore();
}

/**
 * 合成带样式贴码，返回画布（调用方自行 toBlob 下载）。
 *
 * 版式：青绿圆角外框 → 标题 → 白色面板（二维码 / 设备编号 / 扫码提示 / 三步流程 /
 * 底部说明 / 支付标识）。尺寸固定 1200 宽，高度随备注折行数动态计算。
 */
export function renderCabinetQrPoster({
  deviceId,
  qrImage,
  payMarks,
  servicePhone
}: CabinetQrPosterOptions): HTMLCanvasElement {
  const scratch = document.createElement('canvas').getContext('2d');
  if (!scratch) throw new Error('当前浏览器不支持 Canvas');

  const notes = [...BASE_NOTES];
  const phone = (servicePhone ?? '').trim();
  if (phone) notes.push(`客服电话：${phone}`);

  const contentX = PANEL_INSET + PANEL_PAD_X;
  const contentW = W - contentX * 2;

  // 先量后画：备注折行数决定面板高度
  setFont(scratch, NOTE_SIZE, 500);
  const noteLines = notes.map((note) => wrapLines(scratch, note, contentW - NOTE_INDENT));
  const notesH = noteLines.reduce(
    (sum, lines, idx) => sum + lines.length * NOTE_LINE_H + (idx > 0 ? NOTE_GAP : 0),
    0
  );
  const stepsH = STEPS.length * PILL_H + (STEPS.length - 1) * PILL_GAP;
  const panelH =
    PANEL_PAD_TOP +
    QR_SIZE +
    36 +
    (DEVICE_SIZE + 20) +
    24 +
    (HINT_SIZE + 16) +
    44 +
    stepsH +
    48 +
    notesH +
    PAY_ROW_PAD +
    PAY_MARK_H +
    PANEL_PAD_BOTTOM;
  const H = HEADER_H + panelH + PANEL_INSET;

  const canvas = document.createElement('canvas');
  canvas.width = W;
  canvas.height = H;
  const ctx = canvas.getContext('2d');
  if (!ctx) throw new Error('当前浏览器不支持 Canvas');

  // 外框
  roundRectPath(ctx, 0, 0, W, H, OUTER_RADIUS);
  ctx.fillStyle = BRAND;
  ctx.fill();

  // 标题
  ctx.textAlign = 'center';
  ctx.textBaseline = 'middle';
  setFont(ctx, TITLE_SIZE, 800);
  ctx.fillStyle = WHITE;
  ctx.fillText(TITLE, W / 2, HEADER_H / 2 + 4);

  // 白色面板
  roundRectPath(ctx, PANEL_INSET, HEADER_H, W - PANEL_INSET * 2, panelH, PANEL_RADIUS);
  ctx.fillStyle = WHITE;
  ctx.fill();

  let y = HEADER_H + PANEL_PAD_TOP;

  // 二维码：整数倍最近邻放大，关掉插值避免码点发虚
  ctx.imageSmoothingEnabled = false;
  ctx.drawImage(qrImage, contentX, y, QR_SIZE, QR_SIZE);
  ctx.imageSmoothingEnabled = true;
  y += QR_SIZE + 36;

  // 设备编号
  const deviceText = `设备编号：${deviceId}`;
  fitFontSize(ctx, deviceText, contentW, DEVICE_SIZE, 700);
  ctx.textAlign = 'center';
  ctx.fillStyle = INK;
  ctx.fillText(deviceText, W / 2, y + DEVICE_SIZE / 2 + 10);
  y += DEVICE_SIZE + 20 + 24;

  // 扫码提示
  setFont(ctx, HINT_SIZE, 500);
  ctx.fillStyle = INK_SOFT;
  ctx.fillText(SCAN_HINT, W / 2, y + HINT_SIZE / 2 + 8);
  y += HINT_SIZE + 16 + 44;

  // 三步流程
  for (let i = 0; i < STEPS.length; i++) {
    const step = STEPS[i];
    roundRectPath(ctx, contentX, y, contentW, PILL_H, PILL_H / 2);
    ctx.fillStyle = BRAND;
    ctx.fill();

    setFont(ctx, STEP_TEXT_SIZE, 800);
    const textW = ctx.measureText(step.title).width;
    const groupW = STEP_ICON_SIZE + 36 + STEP_INDEX_D + 28 + textW;
    const cy = y + PILL_H / 2;
    let gx = contentX + (contentW - groupW) / 2;

    drawStepIcon(ctx, step.icon, gx, cy - STEP_ICON_SIZE / 2);
    gx += STEP_ICON_SIZE + 36;

    ctx.beginPath();
    ctx.arc(gx + STEP_INDEX_D / 2, cy, STEP_INDEX_D / 2, 0, Math.PI * 2);
    ctx.fillStyle = WHITE;
    ctx.fill();
    setFont(ctx, 50, 800);
    ctx.textAlign = 'center';
    ctx.fillStyle = BRAND;
    ctx.fillText(String(i + 1), gx + STEP_INDEX_D / 2, cy + 3);
    gx += STEP_INDEX_D + 28;

    setFont(ctx, STEP_TEXT_SIZE, 800);
    ctx.textAlign = 'left';
    ctx.fillStyle = WHITE;
    ctx.fillText(step.title, gx, cy + 3);

    y += PILL_H;
    if (i < STEPS.length - 1) {
      drawChevron(ctx, W / 2, y + PILL_GAP / 2);
      y += PILL_GAP;
    }
  }
  y += 48;

  // 底部说明
  noteLines.forEach((lines, idx) => {
    ctx.beginPath();
    ctx.arc(contentX + 8, y + NOTE_LINE_H / 2, 7, 0, Math.PI * 2);
    ctx.fillStyle = BRAND;
    ctx.fill();
    setFont(ctx, NOTE_SIZE, 500);
    ctx.textAlign = 'left';
    ctx.fillStyle = INK_SOFT;
    lines.forEach((line, lineIdx) => {
      ctx.fillText(line, contentX + NOTE_INDENT, y + NOTE_LINE_H / 2 + lineIdx * NOTE_LINE_H + 2);
    });
    y += lines.length * NOTE_LINE_H + (idx < noteLines.length - 1 ? NOTE_GAP : 0);
  });
  y += PAY_ROW_PAD;

  // 支付标识：两家官方素材等高、原比例绘制，整体居中；标识间留 1 个标识高度
  const marks = [payMarks.wechat, payMarks.alipay];
  const markWidths = marks.map((img) => (img.naturalWidth * PAY_MARK_H) / img.naturalHeight);
  const marksW = markWidths.reduce((sum, w) => sum + w, 0) + PAY_MARK_GAP * (marks.length - 1);
  let mx = (W - marksW) / 2;
  marks.forEach((img, idx) => {
    ctx.drawImage(img, mx, y, markWidths[idx], PAY_MARK_H);
    mx += markWidths[idx] + PAY_MARK_GAP;
  });

  return canvas;
}

/** Blob → 已解码图片（objectURL 用完即回收）。 */
export function loadImageFromBlob(blob: Blob): Promise<HTMLImageElement> {
  return new Promise((resolve, reject) => {
    const url = URL.createObjectURL(blob);
    const img = new Image();
    img.onload = () => {
      URL.revokeObjectURL(url);
      resolve(img);
    };
    img.onerror = () => {
      URL.revokeObjectURL(url);
      reject(new Error('二维码图片解码失败'));
    };
    img.src = url;
  });
}

/** 静态资源 URL（官方支付标识素材）→ 已解码图片。 */
export function loadImageFromUrl(url: string, label: string): Promise<HTMLImageElement> {
  return new Promise((resolve, reject) => {
    const img = new Image();
    img.onload = () => resolve(img);
    img.onerror = () => reject(new Error(`${label}素材加载失败`));
    img.src = url;
  });
}

export function canvasToPngBlob(canvas: HTMLCanvasElement): Promise<Blob> {
  return new Promise((resolve, reject) => {
    canvas.toBlob((blob) => {
      if (blob) resolve(blob);
      else reject(new Error('贴码导出失败'));
    }, 'image/png');
  });
}
