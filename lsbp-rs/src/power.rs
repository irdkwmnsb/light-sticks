//! Hard current limit applied to the color before it reaches the LEDs.
//!
//! The protocol state (and the ping) keeps the requested color; only the
//! output is dimmed (section 9, electrical load).

use crate::Rgb;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct PowerBudget {
    /// Pixels lit with the same color.
    pub pixels: u32,
    /// Current of one color channel of one pixel at 255, in mA.
    pub channel_ma: u32,
    /// Maximum total LED current, in mA.
    pub budget_ma: u32,
}

impl PowerBudget {
    /// Estimated LED current for `color`, in mA.
    pub fn current_ma(&self, color: Rgb) -> u32 {
        let sum = color.r as u64 + color.g as u64 + color.b as u64;
        (sum * self.pixels as u64 * self.channel_ma as u64 / 255) as u32
    }

    /// `color` scaled down proportionally so that the estimated current
    /// fits the budget; unchanged if it already fits.
    pub fn limit(&self, color: Rgb) -> Rgb {
        let need = self.current_ma(color) as u64;
        let budget = self.budget_ma as u64;
        if need <= budget {
            return color;
        }
        let scale = |c: u8| (c as u64 * budget / need) as u8;
        Rgb::new(scale(color.r), scale(color.g), scale(color.b))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const BUDGET: PowerBudget = PowerBudget {
        pixels: 100,
        channel_ma: 10,
        budget_ma: 1500,
    };

    #[test]
    fn current_estimate() {
        assert_eq!(BUDGET.current_ma(Rgb::BLACK), 0);
        assert_eq!(BUDGET.current_ma(Rgb::new(255, 0, 0)), 1000);
        assert_eq!(BUDGET.current_ma(Rgb::new(255, 255, 255)), 3000);
    }

    #[test]
    fn fitting_color_is_untouched() {
        let c = Rgb::new(255, 127, 0);
        assert_eq!(BUDGET.limit(c), c);
    }

    #[test]
    fn white_is_halved() {
        let limited = BUDGET.limit(Rgb::new(255, 255, 255));
        assert_eq!(limited, Rgb::new(127, 127, 127));
        assert!(BUDGET.current_ma(limited) <= BUDGET.budget_ma);
    }

    #[test]
    fn limited_never_exceeds_budget() {
        for r in (0..=255).step_by(15) {
            for g in (0..=255).step_by(15) {
                for b in (0..=255).step_by(15) {
                    let limited = BUDGET.limit(Rgb::new(r, g, b));
                    assert!(BUDGET.current_ma(limited) <= BUDGET.budget_ma);
                }
            }
        }
    }
}
