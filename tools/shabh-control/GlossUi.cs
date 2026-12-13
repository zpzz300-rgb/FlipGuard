// Custom GDI+ 3D UI primitives for ShabhControl Pro:
// - Gloss3DButton: Real raised 3D bevel, top glossy highlight, bottom extruded 3D lip, hover/press depth.
// - ElevatedCard: Rounded white card with soft drop-shadow and colored status header stripe.
// - BrandedCanvas: Double-buffered gradient backdrop with subtle ShabhControl watermark emblem & grid.
// C# 5 (.NET Framework 4): no string interpolation ($""), no ?. operator.

using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Text;
using System.Windows.Forms;

namespace ShabhControl
{
    public enum Btn3DStyle
    {
        RoyalBlue,
        Emerald,
        Indigo,
        Amber,
        Rose,
        SkyLight
    }

    /// <summary>Tactile 3D button with top highlight, gradient body, and extruded bottom bevel.</summary>
    public class Gloss3DButton : Control
    {
        public Btn3DStyle Kind = Btn3DStyle.RoyalBlue;
        public int Radius = 10;
        public bool SelectedState = false;
        private bool _hover = false;
        private bool _down = false;

        public Gloss3DButton()
        {
            SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer |
                     ControlStyles.ResizeRedraw | ControlStyles.UserPaint | ControlStyles.SupportsTransparentBackColor, true);
            BackColor = Color.Transparent;
            Font = new Font("Segoe UI", 9.2f, FontStyle.Bold);
            Cursor = Cursors.Hand;
            Size = new Size(120, 36);
        }

        protected override void OnMouseEnter(EventArgs e) { _hover = true; Invalidate(); base.OnMouseEnter(e); }
        protected override void OnMouseLeave(EventArgs e) { _hover = false; _down = false; Invalidate(); base.OnMouseLeave(e); }
        protected override void OnMouseDown(MouseEventArgs e) { if (e.Button == MouseButtons.Left) { _down = true; Invalidate(); } base.OnMouseDown(e); }
        protected override void OnMouseUp(MouseEventArgs e) { _down = false; Invalidate(); base.OnMouseUp(e); }

        public override Size GetPreferredSize(Size proposedSize)
        {
            Size sz = TextRenderer.MeasureText(Text ?? "", Font);
            return new Size(Math.Max(68, sz.Width + Padding.Left + Padding.Right + 22), Math.Max(34, Height));
        }

        protected override void OnTextChanged(EventArgs e)
        {
            base.OnTextChanged(e);
            if (AutoSize) Size = GetPreferredSize(Size.Empty);
            Invalidate();
        }

        private void ColorsFor(out Color top, out Color bot, out Color lip, out Color border, out Color fg)
        {
            Btn3DStyle k = SelectedState && Kind == Btn3DStyle.SkyLight ? Btn3DStyle.RoyalBlue : Kind;
            switch (k)
            {
                case Btn3DStyle.Emerald:
                    top = Color.FromArgb(34, 197, 94); bot = Color.FromArgb(16, 163, 74);
                    lip = Color.FromArgb(15, 118, 56); border = Color.FromArgb(21, 128, 61); fg = Color.White; break;
                case Btn3DStyle.Indigo:
                    top = Color.FromArgb(109, 112, 250); bot = Color.FromArgb(79, 70, 229);
                    lip = Color.FromArgb(55, 48, 163); border = Color.FromArgb(67, 56, 202); fg = Color.White; break;
                case Btn3DStyle.Amber:
                    top = Color.FromArgb(245, 158, 11); bot = Color.FromArgb(217, 119, 6);
                    lip = Color.FromArgb(161, 82, 3); border = Color.FromArgb(180, 83, 9); fg = Color.White; break;
                case Btn3DStyle.Rose:
                    top = Color.FromArgb(244, 63, 94); bot = Color.FromArgb(220, 38, 38);
                    lip = Color.FromArgb(153, 27, 27); border = Color.FromArgb(185, 28, 28); fg = Color.White; break;
                case Btn3DStyle.SkyLight:
                    top = Color.FromArgb(255, 255, 255); bot = Color.FromArgb(228, 239, 253);
                    lip = Color.FromArgb(177, 199, 230); border = Color.FromArgb(186, 207, 236); fg = Color.FromArgb(23, 52, 99); break;
                default: // RoyalBlue
                    top = Color.FromArgb(59, 142, 255); bot = Color.FromArgb(29, 92, 222);
                    lip = Color.FromArgb(18, 57, 156); border = Color.FromArgb(30, 64, 175); fg = Color.White; break;
            }
            if (_hover && Enabled)
            {
                top = Mix(top, Color.White, 0.14f);
                bot = Mix(bot, Color.White, 0.08f);
            }
            if (!Enabled)
            {
                top = Color.FromArgb(203, 213, 225);
                bot = Color.FromArgb(186, 198, 214);
                lip = Color.FromArgb(148, 163, 184);
                border = Color.FromArgb(160, 174, 192);
                fg = Color.FromArgb(100, 116, 139);
            }
        }

        private static Color Mix(Color a, Color b, float t)
        {
            return Color.FromArgb((int)(a.R + (b.R - a.R) * t), (int)(a.G + (b.G - a.G) * t), (int)(a.B + (b.B - a.B) * t));
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            if (Width < 8 || Height < 8) return;
            Graphics g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.TextRenderingHint = TextRenderingHint.ClearTypeGridFit;

            Color top, bot, lip, border, fg;
            ColorsFor(out top, out bot, out lip, out border, out fg);

            int depth = _down ? 1 : 3;
            int yOff = _down ? 2 : 0;

            Rectangle shadowRect = new Rectangle(1, 3, Math.Max(4, Width - 3), Math.Max(4, Height - 4));
            Rectangle faceRect = new Rectangle(1, yOff + 1, Math.Max(4, Width - 3), Math.Max(4, Height - 5));

            // 3D extruded base lip
            if (!_down)
            {
                using (GraphicsPath sp = RoundPath(shadowRect, Radius))
                using (SolidBrush lb = new SolidBrush(lip))
                {
                    g.FillPath(lb, sp);
                }
            }

            // Main gradient face
            using (GraphicsPath fp = RoundPath(faceRect, Radius))
            {
                using (LinearGradientBrush gb = new LinearGradientBrush(faceRect, top, bot, 90f))
                {
                    g.FillPath(gb, fp);
                }
                // Inner glossy top highlight band
                Rectangle glossRect = new Rectangle(faceRect.X + 1, faceRect.Y + 1, Math.Max(2, faceRect.Width - 2), Math.Max(2, faceRect.Height / 2));
                using (GraphicsPath gp = RoundPath(glossRect, Math.Max(2, Radius - 2)))
                using (LinearGradientBrush glb = new LinearGradientBrush(glossRect, Color.FromArgb(75, 255, 255, 255), Color.FromArgb(0, 255, 255, 255), 90f))
                {
                    g.FillPath(glb, gp);
                }
                using (Pen bp = new Pen(border, 1f))
                {
                    g.DrawPath(bp, fp);
                }
            }

            Rectangle txtRect = new Rectangle(faceRect.X + 4, faceRect.Y + (depth > 1 ? 0 : 1), Math.Max(4, faceRect.Width - 8), faceRect.Height);
            TextRenderer.DrawText(g, Text, Font, txtRect, fg,
                TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.RightToLeft | TextFormatFlags.EndEllipsis | TextFormatFlags.SingleLine);
        }

        public static GraphicsPath RoundPath(Rectangle r, int rad)
        {
            GraphicsPath p = new GraphicsPath();
            int d = Math.Min(rad * 2, Math.Min(r.Width, r.Height));
            if (d <= 0) { p.AddRectangle(r); return p; }
            p.AddArc(r.X, r.Y, d, d, 180, 90);
            p.AddArc(r.Right - d, r.Y, d, d, 270, 90);
            p.AddArc(r.Right - d, r.Bottom - d, d, d, 0, 90);
            p.AddArc(r.X, r.Bottom - d, d, d, 90, 90);
            p.CloseFigure();
            return p;
        }
    }

    /// <summary>Modern gradient workspace panel with subtle tech grid and ghost emblem watermark.</summary>
    public class BrandedCanvas : FlowLayoutPanel
    {
        public bool DarkBg = false;

        public BrandedCanvas()
        {
            DoubleBuffered = true;
            ResizeRedraw = true;
        }

        protected override void OnPaintBackground(PaintEventArgs e)
        {
            Graphics g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            Rectangle r = ClientRectangle;
            if (r.Width <= 0 || r.Height <= 0) return;

            Color c1 = DarkBg ? Color.FromArgb(14, 21, 37) : Color.FromArgb(236, 243, 252);
            Color c2 = DarkBg ? Color.FromArgb(22, 33, 58) : Color.FromArgb(219, 232, 248);
            using (LinearGradientBrush bg = new LinearGradientBrush(r, c1, c2, 135f))
            {
                g.FillRectangle(bg, r);
            }

            // Subtle architectural dot/grid pattern
            Color dotCol = DarkBg ? Color.FromArgb(24, 148, 163, 184) : Color.FromArgb(32, 37, 99, 235);
            using (SolidBrush db = new SolidBrush(dotCol))
            {
                for (int x = 24; x < r.Width; x += 36)
                    for (int y = 24; y < r.Height; y += 36)
                        g.FillEllipse(db, x, y, 2, 2);
            }

            // Subtle branded ghost emblem + app mark in bottom-left corner
            int cx = 105;
            int cy = Math.Max(110, r.Height - 105);
            Color wmCol = DarkBg ? Color.FromArgb(16, 255, 255, 255) : Color.FromArgb(22, 30, 64, 175);
            using (SolidBrush wb = new SolidBrush(wmCol))
            using (Pen wp = new Pen(wmCol, 3f))
            {
                g.DrawEllipse(wp, cx - 54, cy - 54, 108, 108);
                g.FillEllipse(wb, cx - 26, cy - 30, 52, 52);
                g.FillRectangle(wb, cx - 26, cy - 4, 52, 30);
                g.DrawString("SHABH DVR PRO", new Font("Segoe UI", 8.5f, FontStyle.Bold), wb, cx - 50, cy + 60);
            }
        }
    }

    public class SidebarPanel : Panel
    {
        public bool DarkTheme = false;
        public SidebarPanel() { DoubleBuffered = true; ResizeRedraw = true; }
        protected override void OnPaintBackground(PaintEventArgs e)
        {
            Rectangle r = ClientRectangle;
            if (r.Width <= 0 || r.Height <= 0) return;
            Color top = DarkTheme ? Color.FromArgb(11, 17, 32) : Color.FromArgb(18, 36, 77);
            Color bot = DarkTheme ? Color.FromArgb(18, 28, 52) : Color.FromArgb(28, 59, 122);
            using (LinearGradientBrush br = new LinearGradientBrush(r, top, bot, 90f))
            {
                e.Graphics.FillRectangle(br, r);
            }
        }
    }

    public class Card3DPanel : Panel
    {
        public Color AccentColor = Color.FromArgb(37, 99, 235);
        public Color FaceColor = Color.White;
        public Color LineColor = Color.FromArgb(199, 215, 238);
        public int Radius = 14;

        public Card3DPanel()
        {
            DoubleBuffered = true;
            ResizeRedraw = true;
            BackColor = Color.Transparent;
        }

        protected override void OnPaintBackground(PaintEventArgs e)
        {
            base.OnPaintBackground(e);
            Graphics g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            Rectangle sh = new Rectangle(4, 5, Math.Max(10, Width - 7), Math.Max(10, Height - 7));
            Rectangle face = new Rectangle(1, 1, Math.Max(10, Width - 7), Math.Max(10, Height - 7));
            using (GraphicsPath sp = Gloss3DButton.RoundPath(sh, Radius))
            using (SolidBrush sb = new SolidBrush(Color.FromArgb(28, 15, 23, 42)))
            {
                g.FillPath(sb, sp);
            }
            using (GraphicsPath fp = Gloss3DButton.RoundPath(face, Radius))
            {
                using (SolidBrush fb = new SolidBrush(FaceColor)) g.FillPath(fb, fp);
                g.SetClip(fp);
                using (SolidBrush ab = new SolidBrush(AccentColor)) g.FillRectangle(ab, face.X, face.Y, face.Width, 5);
                g.ResetClip();
                using (Pen bp = new Pen(LineColor, 1.2f)) g.DrawPath(bp, fp);
            }
        }
    }
}
