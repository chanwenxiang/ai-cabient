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
const BADGE_ROW_H = 92;
const BADGE_GAP = 72;
const BADGE_ICON_TEXT_GAP = 18;
const BADGE_FONT = 48;

/** 品牌青绿（admin main.css `--app-primary` 亮色档）。贴码是印刷品，固定色值不随主题漂移。 */
const BRAND = '#0f766e';
const WHITE = '#ffffff';
const INK = '#111827';
const INK_SOFT = '#374151';
const WECHAT = '#07c160';
const ALIPAY = '#1677ff';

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

/** 支付标识：矢量重绘的官方标识风格图形 + 深色文字（不用官方位图，规避素材授权问题）。 */
const PAY_BADGES = [
  { label: '微信支付', kind: 'wxpay', iconWidth: 104 },
  { label: '支付宝', kind: 'alipay', iconWidth: 88 }
] as const;

/** 折行时不允许出现在行首的标点（略微溢出比「，」独占行首好看）。 */
const NO_LINE_START = '，。；：、！？）】%';

export interface CabinetQrPosterOptions {
  deviceId: string;
  /** 普通链接二维码图片（`/devices/{id}/qr.png` 解码结果）。 */
  qrImage: CanvasImageSource;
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

/** 微信支付标识：绿色椭圆对话气泡（左下尖角）+ 白色对勾，右臂穿出气泡右上边缘并以绿色延伸（宽约 104）。 */
function drawWechatPayMark(ctx: CanvasRenderingContext2D, x: number, cy: number) {
  const cx = x + 48;
  const cy0 = cy - 4;
  const rx = 46;
  const ry = 37;
  const sx = cx - 24;
  const sy = cy0 - 2;
  const vx = cx - 4;
  const vy = cy0 + 16;
  const ex = cx + 50;
  const ey = cy0 - 30;

  ctx.save();
  ctx.fillStyle = WECHAT;
  // 椭圆气泡 + 左下尖角
  ctx.beginPath();
  ctx.ellipse(cx, cy0, rx, ry, 0, 0, Math.PI * 2);
  ctx.fill();
  ctx.beginPath();
  ctx.moveTo(cx - 30, cy0 + 24);
  ctx.lineTo(cx - 40, cy0 + 46);
  ctx.lineTo(cx - 10, cy0 + 34);
  ctx.closePath();
  ctx.fill();

  ctx.lineCap = 'butt';
  ctx.lineJoin = 'miter';
  const checkPath = () => {
    ctx.beginPath();
    ctx.moveTo(sx, sy);
    ctx.lineTo(vx, vy);
    ctx.lineTo(ex, ey);
  };

  // 气泡边缘缺口：只在外圈带状区域用加粗白线切开，气泡内的对勾保持原粗细
  ctx.save();
  ctx.beginPath();
  ctx.ellipse(cx, cy0, rx, ry, 0, 0, Math.PI * 2);
  ctx.ellipse(cx, cy0, rx * 0.78, ry * 0.78, 0, 0, Math.PI * 2);
  ctx.clip('evenodd');
  ctx.strokeStyle = WHITE;
  ctx.lineWidth = 21;
  checkPath();
  ctx.stroke();
  ctx.restore();

  // 白色对勾：右臂穿出气泡右上边缘
  ctx.strokeStyle = WHITE;
  ctx.lineWidth = 9;
  checkPath();
  ctx.stroke();

  // 气泡外的绿色延伸段：与气泡之间留一道白缝
  for (let i = 0; i <= 100; i++) {
    const t = i / 100;
    const px = vx + (ex - vx) * t;
    const py = vy + (ey - vy) * t;
    if (((px - cx) / (rx * 1.12)) ** 2 + ((py - cy0) / (ry * 1.12)) ** 2 > 1) {
      ctx.strokeStyle = WECHAT;
      ctx.lineWidth = 9;
      ctx.beginPath();
      ctx.moveTo(px, py);
      ctx.lineTo(ex, ey);
      ctx.stroke();
      break;
    }
  }
  ctx.restore();
}

/** 支付宝标识：蓝色圆角方 + 白色「支」（88×88）。 */
function drawAlipayMark(ctx: CanvasRenderingContext2D, x: number, cy: number) {
  ctx.save();
  ctx.fillStyle = ALIPAY;
  roundRectPath(ctx, x, cy - 44, 88, 88, 22);
  ctx.fill();
  setFont(ctx, 58, 800);
  ctx.textAlign = 'center';
  ctx.textBaseline = 'middle';
  ctx.fillStyle = WHITE;
  ctx.fillText('支', x + 44, cy + 3);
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
    44 +
    BADGE_ROW_H +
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
  y += 44;

  // 支付标识：官方标识风格图形 + 深色文字，整体居中
  setFont(ctx, BADGE_FONT, 700);
  const badgeWidths = PAY_BADGES.map(
    (b) => b.iconWidth + BADGE_ICON_TEXT_GAP + ctx.measureText(b.label).width
  );
  const badgesW = badgeWidths.reduce((sum, w) => sum + w, 0) + BADGE_GAP * (PAY_BADGES.length - 1);
  const badgeCy = y + BADGE_ROW_H / 2;
  let bx = (W - badgesW) / 2;
  PAY_BADGES.forEach((badge, idx) => {
    if (badge.kind === 'wxpay') drawWechatPayMark(ctx, bx, badgeCy);
    else drawAlipayMark(ctx, bx, badgeCy);
    setFont(ctx, BADGE_FONT, 700);
    ctx.textAlign = 'left';
    ctx.textBaseline = 'middle';
    ctx.fillStyle = INK;
    ctx.fillText(badge.label, bx + badge.iconWidth + BADGE_ICON_TEXT_GAP, badgeCy + 2);
    bx += badgeWidths[idx] + BADGE_GAP;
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

export function canvasToPngBlob(canvas: HTMLCanvasElement): Promise<Blob> {
  return new Promise((resolve, reject) => {
    canvas.toBlob((blob) => {
      if (blob) resolve(blob);
      else reject(new Error('贴码导出失败'));
    }, 'image/png');
  });
}
