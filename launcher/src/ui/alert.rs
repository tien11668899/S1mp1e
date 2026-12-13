//! UIAlertController's .alert as iOS 26 draws it, read in the component catalog (probe v27, rK1 stages alert1–3,
//! dark, 2026-12-09):
//!
//! - 320 pt wide, centred, corner 34 (continuous), the alert glass (`Material::alert`); behind it black at 0.48.
//! - Title Headline 17 (semibold) and message Subhead 15 (secondaryLabel), both leading-aligned, 30 pt in from each
//!   side: the title 22 pt down, the message 28 pt below the title's top; the header ends 4.33 under the message.
//! - Actions are 48 pt capsules filled with tertiarySystemFill, their titles Body 17 semibold in labelColor (a
//!   destructive one in systemRed), 16 pt in from the sides and 16 pt under the header, 16 pt above the bottom: two
//!   side by side (8 apart, cancel on the left), three or more stacked (8 apart, cancel last).
//! - A text field is a 48 pt capsule (tertiarySystemFill) 15 pt in from the sides, 12 pt under the header, its text
//!   Body 14 15 pt in; the actions follow 20.33 pt under it.
//! - It comes in scaled 1.2 → 1 while it and the dimming fade in, one critically damped spring (CASpringAnimation
//!   stiffness 522.35, damping 45.71: response 0.275); it goes by fading alone on the same spring.

use super::style::{self, font, spring};
use super::*;
use crate::glass::{Material, Shape};

pub const WIDTH: f32 = 320.0;
const SIDE: f32 = 30.0;
const TOP: f32 = 22.0;
const TITLE_LINE: f32 = 20.333;
const TITLE_TO_MESSAGE: f32 = 28.0;
const MESSAGE_LINE: f32 = 18.0;
const HEADER_END: f32 = 4.333;
const BUTTON: f32 = 48.0;
const GAP: f32 = 8.0;
const PAD: f32 = 16.0;
const FIELD_X: f32 = 15.0;
const FIELD_TOP: f32 = 12.0;
const FIELD_TO_BUTTONS: f32 = 20.333;
const DIM: f32 = 0.48;

/// One alert's content.
pub struct AlertContent {
    pub title: String,
    pub message: String,
    /// a sign-in code shown large under the message (custom content)
    pub code: Option<String>,
    /// (title, destructive, cancel); hits are SheetButton(index into this list)
    pub actions: Vec<(String, bool, bool)>,
    /// a text field's placeholder
    pub field: Option<String>,
}

impl Ui {
    /// Lines a text takes at `width` (its own line breaks kept).
    fn alert_lines(p: &mut Painter, text: &str, size: f32, weight: Weight, width: f32) -> f32 {
        text.split('\n').map(|l| (p.measure(l, size, weight) / width).ceil().max(1.0)).sum()
    }

    pub(super) fn draw_alert(&mut self, p: &mut Painter, c: &AlertContent, closing: bool) {
        let pal = self.pal;
        let [w, h] = self.size;
        let a = self.anim(Key::SheetIn, if closing { 0.0 } else { 1.0 }, spring::ALERT).clamp(0.0, 1.0);
        // the dimming lies over the whole finished page and under the alert's glass (the modal layer's content)
        p.rect(Layer::Content, [0.0, 0.0, w, h], [0.0; 4], [0.0, 0.0, 0.0, DIM * a]);
        if !closing {
            p.hit(Hit::SheetScrim, [0.0, 0.0, w, h]);
        }
        let inner = WIDTH - 2.0 * SIDE;
        let title_lines = Self::alert_lines(p, &c.title, font::TITLE3, Weight::Semibold, inner).min(3.0);
        let message_lines = if c.message.is_empty() { 0.0 } else { Self::alert_lines(p, &c.message, 15.0, Weight::Regular, inner).min(8.0) };
        let code_h = if c.code.is_some() { 8.0 + 36.0 } else { 0.0 };
        let header = TOP
            + TITLE_LINE * (title_lines - 1.0)
            + if message_lines > 0.0 { TITLE_TO_MESSAGE + MESSAGE_LINE * message_lines } else { TITLE_LINE }
            + code_h
            + HEADER_END;
        let n = c.actions.len();
        let stacked = n != 2;
        let buttons_h = if stacked { n as f32 * BUTTON + (n.saturating_sub(1)) as f32 * GAP } else { BUTTON };
        let field_h = if c.field.is_some() { FIELD_TOP + BUTTON + FIELD_TO_BUTTONS } else { PAD };
        let ah = (header + field_h + buttons_h + PAD).min(h - 24.0);
        // comes in from ×1.2, leaves by fading alone
        let k = if closing { 1.0 } else { 1.2 - 0.2 * a };
        // the whole alert is one UIFlexInteraction (rA8, its spec by 320 × h): held, it lifts (×1.015 on a 152 pt alert)
        // and the finger stretches it and drags it along; let go, all of it springs back from where it is
        let spec = super::flex::spec(WIDTH, ah);
        let lift = super::flex::lift_scale(&spec, WIDTH, ah) - 1.0;
        let (q, fkx, fky, fdx, fdy) = self
            .flex
            .iter()
            .rev()
            .find(|f| f.hit == Hit::SheetCard)
            .map_or((0.0, 0.0, 0.0, 0.0, 0.0), |f| (f.lift.x, f.stretch[0].x, f.stretch[1].x, f.stretch[2].x, f.stretch[3].x));
        let (kx, ky) = (k * (1.0 + lift * q + fkx - fky), k * (1.0 + lift * q - fkx + fky));
        let kt = (kx + ky) * 0.5;
        // S1MP1E_FLEXLOG=<file> (devtools): the alert's flex per frame
        if let Some(path) = crate::dev::var("S1MP1E_FLEXLOG") {
            let line = format!("{:.4},alert,{q:.5},{fkx:.5},{fky:.5},{fdx:.3},{fdy:.3},{kx:.5},{ky:.5}\n", self.time);
            if let Ok(mut f) = std::fs::OpenOptions::new().create(true).append(true).open(path) {
                let _ = std::io::Write::write_all(&mut f, line.as_bytes());
            }
        }
        let (cx, cy) = (w * 0.5 + fdx, h * 0.5 + fdy);
        let at = |u: f32, v: f32| [cx + (u - WIDTH * 0.5) * kx, cy + (v - ah * 0.5) * ky];
        let r = [w * 0.5 - WIDTH * 0.5, h * 0.5 - ah * 0.5, WIDTH, ah];
        let g = Material::alert(ah, p.light).to_gpu(&Shape::new(WIDTH * kx, ah * ky, 34.0 * kx.min(ky)), [cx * p.scale, cy * p.scale], a);
        p.sc().glass.push(g);
        // its lights (BigGlow 0.066 and a 160 pt LittleGlow under the finger), clipped to it
        for f in self.flex.iter().filter(|f| f.hit == Hit::SheetCard) {
            let rel = f.glow_rel();
            let at_g = [cx + rel[0] * kx, cy + rel[1] * ky];
            let g = f.glow_gpu(self.time, ([cx, cy], [WIDTH * 0.5 * kx, ah * 0.5 * ky], 34.0 * kx.min(ky)), at_g, kt, p.scale, p.light);
            p.sc().flex_glows.push(g);
        }
        if !closing {
            p.hit(Hit::SheetCard, r);
        }
        let fade = |col: [f32; 4]| style::with_alpha(col, a);
        // header
        let o = at(SIDE, TOP);
        let mut t = label(&c.title, o[0], o[1], font::TITLE3 * kt, Weight::Semibold, fade(pal.label), Align::Left);
        t.line_height = TITLE_LINE * ky;
        t.max_width = inner * kx;
        t.lines = 3;
        p.text(Layer::Overlay, t);
        let mut y = TOP + TITLE_LINE * (title_lines - 1.0);
        if message_lines > 0.0 {
            y += TITLE_TO_MESSAGE;
            let o = at(SIDE, y);
            let mut m = label(&c.message, o[0], o[1], 15.0 * kt, Weight::Regular, fade(pal.secondary), Align::Left);
            m.line_height = MESSAGE_LINE * ky;
            m.max_width = inner * kx;
            m.lines = 8;
            p.text(Layer::Overlay, m);
            y += MESSAGE_LINE * message_lines;
        } else {
            y += TITLE_LINE;
        }
        if let Some(code) = &c.code {
            let o = at(WIDTH * 0.5, y + 8.0);
            p.text(Layer::Overlay, label(code, o[0], o[1], 28.0 * kt, Weight::Semibold, fade(pal.label), Align::Center));
            y += code_h;
        }
        y += HEADER_END;
        // the text field
        if let Some(ph) = &c.field {
            y += FIELD_TOP;
            let o = at(FIELD_X, y);
            let fr = [o[0], o[1], (WIDTH - 2.0 * FIELD_X) * kx, BUTTON * ky];
            p.rect(Layer::Overlay, fr, [BUTTON * 0.5 * ky; 4], fade(pal.field));
            if let Some(f) = &self.field {
                let (text, col) = if f.text.is_empty() { (ph.clone(), pal.tertiary) } else { (f.text.clone(), pal.label) };
                let ty = fr[1] + (BUTTON - font::BODY_LINE) * 0.5 * ky;
                let mut tt = label(&text, fr[0] + 15.0 * kx, ty, font::BODY * kt, Weight::Regular, fade(col), Align::Left);
                tt.clip = Some([fr[0] + 12.0 * kx, fr[1], fr[2] - 24.0 * kx, fr[3]]);
                p.text(Layer::Overlay, tt);
                // caret (UITextCursorView's blink)
                let ca = if self.down.is_some() { 1.0 } else { style::caret_alpha(self.time - self.caret_moved) };
                if ca > 0.0 {
                    let before = &f.text[..f.caret.min(f.text.len())];
                    let cxp = fr[0] + 15.0 * kx + p.measure(before, font::BODY, Weight::Regular) * kt;
                    p.rect(
                        Layer::Overlay,
                        [cxp.min(fr[0] + fr[2] - 15.0 * kx), ty, 2.0 * kx, font::BODY_LINE * ky],
                        [1.0; 4],
                        fade(style::with_alpha(pal.tint, ca)),
                    );
                }
                if let Some(e) = &f.error {
                    p.text(
                        Layer::Overlay,
                        label(e, fr[0] + 15.0 * kx, fr[1] + fr[3] + 3.0 * ky, font::FOOTNOTE * kt, Weight::Regular, fade(pal.red), Align::Left),
                    );
                }
            }
            if !closing {
                p.hit(Hit::SheetField, fr);
            }
            y += BUTTON + FIELD_TO_BUTTONS;
        } else {
            y += PAD;
        }
        // actions: cancel left of two, last of a column
        let mut order: Vec<usize> = (0..n).collect();
        if stacked {
            order.sort_by_key(|&i| c.actions[i].2);
        } else {
            order.sort_by_key(|&i| !c.actions[i].2);
        }
        let bw = if stacked { WIDTH - 2.0 * PAD } else { (WIDTH - 2.0 * PAD - GAP) * 0.5 };
        for (slot, &i) in order.iter().enumerate() {
            let (title, destructive, _) = &c.actions[i];
            let (u, v) = if stacked { (PAD, y + (BUTTON + GAP) * slot as f32) } else { (PAD + (bw + GAP) * slot as f32, y) };
            let o = at(u, v);
            let br = [o[0], o[1], bw * kx, BUTTON * ky];
            let hit = Hit::SheetButton(i as u8);
            // UIAlertController's press (rA8, 2026-12-11: the _UIAlertControllerFilledBackgroundView under the finger goes
            // to opacity 0.4 in ~0.1 s): the press slides between the actions with the finger and lights none off the
            // alert; a pointer resting on one (no press) brightens its fill a little
            let pressing = matches!(self.down, Some(Hit::SheetButton(_)) | Some(Hit::SheetCard));
            let pressed = pressing && inside(br, self.pointer);
            let dim = self.anim(Key::AlertDim(i as u8), if pressed { 1.0 } else { 0.0 }, (0.1, 1.0)).clamp(0.0, 1.0);
            let hot = !pressing && self.hover == Some(hit);
            let base = if hot { style::mix(pal.field, [1.0, 1.0, 1.0, pal.field[3] + 0.1], 0.25) } else { pal.field };
            p.rect(Layer::Overlay, br, [BUTTON * 0.5 * ky; 4], fade(style::with_alpha(base, 1.0 - 0.6 * dim)));
            let col = if *destructive { pal.red } else { pal.label };
            let lo = [br[0] + br[2] * 0.5, br[1] + (BUTTON - TITLE_LINE) * 0.5 * ky];
            let mut lt = label(title, lo[0], lo[1], font::TITLE3 * kt, Weight::Semibold, fade(col), Align::Center);
            lt.line_height = TITLE_LINE * ky;
            p.text(Layer::Overlay, lt);
            if !closing {
                p.hit(hit, br);
            }
        }
    }
}
