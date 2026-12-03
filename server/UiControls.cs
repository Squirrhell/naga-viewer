using System.Drawing.Drawing2D;
using System.ComponentModel;
using System.Windows.Forms;

namespace ViewerMvp.Server;

internal sealed class RoundedPanel : Panel
{
    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public int CornerRadius { get; set; } = 18;

    public RoundedPanel()
    {
        SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint |
                 ControlStyles.OptimizedDoubleBuffer | ControlStyles.ResizeRedraw, true);
    }

    protected override void OnPaintBackground(PaintEventArgs e)
    {
        e.Graphics.SmoothingMode = SmoothingMode.AntiAlias;
        e.Graphics.Clear(Parent?.BackColor ?? BackColor);

        if (Width <= 0 || Height <= 0) return;

        using var path = UiDrawing.CreateRoundedRectangle(
            new Rectangle(0, 0, Width - 1, Height - 1), CornerRadius);
        using var brush = new SolidBrush(BackColor);
        e.Graphics.FillPath(brush, path);
    }
}

internal sealed class RoundedButton : Button
{
    private bool _hovered;
    private bool _pressed;
    private bool _isActive;

    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public int CornerRadius { get; set; } = 12;

    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public string IconGlyph { get; set; } = "";

    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public bool IsActive
    {
        get => _isActive;
        set
        {
            if (_isActive == value) return;
            _isActive = value;
            Invalidate();
        }
    }

    public RoundedButton()
    {
        SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint |
                 ControlStyles.OptimizedDoubleBuffer | ControlStyles.ResizeRedraw, true);
        FlatStyle = FlatStyle.Flat;
        FlatAppearance.BorderSize = 0;
        UseVisualStyleBackColor = false;
        Cursor = Cursors.Hand;
        TextAlign = ContentAlignment.MiddleLeft;
    }

    protected override void OnPaint(PaintEventArgs e)
    {
        e.Graphics.SmoothingMode = SmoothingMode.AntiAlias;
        e.Graphics.Clear(Parent?.BackColor ?? BackColor);

        var fill = !Enabled
            ? Color.FromArgb(210, 210, 216)
            : _pressed
                ? FlatAppearance.MouseDownBackColor
                : _hovered
                    ? FlatAppearance.MouseOverBackColor
                    : IsActive
                        ? Color.FromArgb(52, 255, 255, 255)
                        : BackColor;

        if (Width > 0 && Height > 0)
        {
            using var path = UiDrawing.CreateRoundedRectangle(
                new Rectangle(0, 0, Width - 1, Height - 1), CornerRadius);
            using var brush = new SolidBrush(fill);
            e.Graphics.FillPath(brush, path);
        }

        var textBounds = Rectangle.Inflate(ClientRectangle, -16, 0);
        if (!string.IsNullOrEmpty(IconGlyph))
        {
            using var iconFont = new Font("Segoe MDL2 Assets", 13f);
            var iconBounds = new Rectangle(textBounds.Left, 0, 24, Height);
            TextRenderer.DrawText(e.Graphics, IconGlyph, iconFont, iconBounds, ForeColor,
                TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.NoPadding);
            textBounds.X += 30;
            textBounds.Width -= 30;
        }

        TextRenderer.DrawText(e.Graphics, Text, Font, textBounds, ForeColor,
            TextFormatFlags.VerticalCenter | TextFormatFlags.Left | TextFormatFlags.EndEllipsis);

        if (Focused && ShowFocusCues)
        {
            var focusBounds = Rectangle.Inflate(ClientRectangle, -5, -5);
            ControlPaint.DrawFocusRectangle(e.Graphics, focusBounds, ForeColor, fill);
        }
    }

    protected override void OnMouseEnter(EventArgs e)
    {
        _hovered = true;
        Invalidate();
        base.OnMouseEnter(e);
    }

    protected override void OnMouseLeave(EventArgs e)
    {
        _hovered = false;
        _pressed = false;
        Invalidate();
        base.OnMouseLeave(e);
    }

    protected override void OnMouseDown(MouseEventArgs e)
    {
        if (e.Button == MouseButtons.Left) _pressed = true;
        Invalidate();
        base.OnMouseDown(e);
    }

    protected override void OnMouseUp(MouseEventArgs e)
    {
        _pressed = false;
        Invalidate();
        base.OnMouseUp(e);
    }

    protected override void OnEnabledChanged(EventArgs e)
    {
        _pressed = false;
        Invalidate();
        base.OnEnabledChanged(e);
    }
}

internal sealed class ToggleSwitch : Control
{
    private readonly System.Windows.Forms.Timer _animationTimer;
    private float _position;
    private float _targetPosition;
    private bool _checked;
    private bool _hovered;
    private bool _pressed;

    public event EventHandler? Toggled;

    public bool Checked => _checked;

    public ToggleSwitch()
    {
        SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint |
                 ControlStyles.OptimizedDoubleBuffer | ControlStyles.ResizeRedraw |
                 ControlStyles.Selectable, true);
        AccessibleRole = AccessibleRole.CheckButton;
        AccessibleName = "Activer ou désactiver le partage";
        Cursor = Cursors.Hand;
        Size = new Size(54, 30);
        TabStop = true;

        _animationTimer = new System.Windows.Forms.Timer { Interval = 15 };
        _animationTimer.Tick += (_, _) =>
        {
            var difference = _targetPosition - _position;
            if (Math.Abs(difference) < 0.02f)
            {
                _position = _targetPosition;
                _animationTimer.Stop();
            }
            else
            {
                _position += difference * 0.32f;
            }

            Invalidate();
        };
    }

    public void SetChecked(bool value)
    {
        _checked = value;
        _targetPosition = value ? 1f : 0f;
        _animationTimer.Start();
    }

    protected override void OnPaint(PaintEventArgs e)
    {
        e.Graphics.SmoothingMode = SmoothingMode.AntiAlias;
        e.Graphics.Clear(Parent?.BackColor ?? BackColor);

        var track = new RectangleF(1, 2, Width - 2, Height - 4);
        var diameter = track.Height - 6;
        var travel = track.Width - diameter - 6;
        var thumbX = track.X + 3 + travel * _position;
        var trackColor = Blend(Color.FromArgb(190, 190, 198), Color.FromArgb(125, 24, 202), _position);

        if (_hovered) trackColor = Blend(trackColor, Color.White, 0.08f);
        if (_pressed) trackColor = Blend(trackColor, Color.Black, 0.08f);

        using (var trackPath = UiDrawing.CreateRoundedRectangle(
                   Rectangle.Round(track), (int)track.Height))
        using (var trackBrush = new SolidBrush(trackColor))
        {
            e.Graphics.FillPath(trackBrush, trackPath);
        }

        using (var thumbBrush = new SolidBrush(Color.White))
        {
            e.Graphics.FillEllipse(thumbBrush, thumbX, track.Y + 3, diameter, diameter);
        }

        if (Focused && ShowFocusCues)
        {
            var focusBounds = Rectangle.Inflate(ClientRectangle, -1, -1);
            ControlPaint.DrawFocusRectangle(e.Graphics, focusBounds, ForeColor, BackColor);
        }
    }

    protected override void OnClick(EventArgs e)
    {
        SetChecked(!_checked);
        Toggled?.Invoke(this, e);
        base.OnClick(e);
    }

    protected override void OnKeyUp(KeyEventArgs e)
    {
        if (e.KeyCode is Keys.Space or Keys.Enter)
        {
            OnClick(EventArgs.Empty);
            e.Handled = true;
        }

        base.OnKeyUp(e);
    }

    protected override void OnMouseEnter(EventArgs e)
    {
        _hovered = true;
        Invalidate();
        base.OnMouseEnter(e);
    }

    protected override void OnMouseLeave(EventArgs e)
    {
        _hovered = false;
        _pressed = false;
        Invalidate();
        base.OnMouseLeave(e);
    }

    protected override void OnMouseDown(MouseEventArgs e)
    {
        if (e.Button == MouseButtons.Left) _pressed = true;
        Invalidate();
        base.OnMouseDown(e);
    }

    protected override void OnMouseUp(MouseEventArgs e)
    {
        _pressed = false;
        Invalidate();
        base.OnMouseUp(e);
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing) _animationTimer.Dispose();
        base.Dispose(disposing);
    }

    private static Color Blend(Color from, Color to, float amount)
    {
        amount = Math.Clamp(amount, 0f, 1f);
        return Color.FromArgb(
            (int)(from.A + (to.A - from.A) * amount),
            (int)(from.R + (to.R - from.R) * amount),
            (int)(from.G + (to.G - from.G) * amount),
            (int)(from.B + (to.B - from.B) * amount));
    }
}

internal static class UiDrawing
{
    public static GraphicsPath CreateRoundedRectangle(Rectangle bounds, int radius)
    {
        var path = new GraphicsPath();
        if (bounds.Width <= 0 || bounds.Height <= 0) return path;

        var diameter = Math.Min(Math.Max(radius * 2, 1), Math.Min(bounds.Width, bounds.Height));
        if (diameter <= 1)
        {
            path.AddRectangle(bounds);
            return path;
        }

        var arc = new Rectangle(bounds.X, bounds.Y, diameter, diameter);
        path.AddArc(arc, 180, 90);
        arc.X = bounds.Right - diameter;
        path.AddArc(arc, 270, 90);
        arc.Y = bounds.Bottom - diameter;
        path.AddArc(arc, 0, 90);
        arc.X = bounds.X;
        path.AddArc(arc, 90, 90);
        path.CloseFigure();
        return path;
    }
}
