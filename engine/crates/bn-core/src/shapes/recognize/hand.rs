//! What is known about hands.
//!
//! All numbers of the recogniser are here and none of them knows a shape: how far a hand is off, how it
//! goes around corners, begins and ends, and what it is worth to say something simpler. Lengths are
//! shares of the size of the drawing unless it says otherwise, angles are in radians. The prices are
//! in units of one number that was chosen freely.

pub(super) struct Hand {
    /// How far a hand is off a piece it draws, as a share of the length of the piece, ...
    pub steady: f64,
    /// ... at least as a share of the whole drawing, ...
    pub floor: f64,
    /// ... and at least on the glass (mm).
    pub glass: f64,
    /// How much more a straight line that is off counts: it is bowed all the way, it does not tremble.
    pub straight: f64,
    /// How far a hand is off in its direction, and how much more on a short piece: this, divided by its
    /// length.
    pub aim: f64,
    pub aim_short: f64,
    /// What being off in the direction counts next to being off in place.
    pub aimed: f64,
    /// How much longer than the piece the way of the pen may be, as a share, and at least.
    pub detour: f64,
    pub place: f64,
    /// Hands round corners: so much at each end of a piece counts less, as a share of the piece and at
    /// most, ...
    pub trim: f64,
    pub trim_most: f64,
    /// ... namely so much.
    pub trimmed: f64,
    /// The radius with which a hand rounds a corner, as a share of the drawing and of the shorter side there, how
    /// far from its tip that is at most, in units of this radius, and what it counts to be off more.
    pub fillet: f64,
    pub fillet_side: f64,
    pub cap: f64,
    pub rounded: f64,
    /// What a corner costs that hardly turns, and the angle at which it is half of that.
    pub shallow: f64,
    pub shallow_at: f64,
    /// Two arcs that meet at less than this angle are one curve.
    pub smooth: f64,
    /// The price of one more piece over that of its numbers, what a tiny one costs, and how long one is that
    /// costs half of that.
    pub piece: f64,
    pub tiny: f64,
    pub tiny_at: f64,
    /// The price of an arc over that of its number, how much more a flat one costs, and how high over
    /// its chord it is flat, as a share of the chord.
    pub bend: f64,
    pub flat: f64,
    pub flat_at: f64,
    /// The price of a smooth line through some points over that of its ends, once, for every time it bends to the other
    /// side and for each such point, and what it counts to be off it and off its direction.
    pub curve: f64,
    pub side: f64,
    pub node: f64,
    pub curve_off: f64,
    pub curve_aimed: f64,
    /// What is off it more than this between two of its points does not go along it.
    pub astray: f64,
    /// How high over its chord a hand bows a straight line, as a share of its length, how much of that to the same side
    /// before a corner and after it speaks for a curve, and how far it stays away from the tip of a corner at a right
    /// angle, as a share of the shorter side there.
    pub bow: f64,
    pub same_way: f64,
    pub tip: f64,
    /// What a corner without anything of that speaks for itself.
    pub crisp: f64,
    /// What it saves when an arc goes on from another one without a corner, as a share of what the bend costs.
    pub goes_on: f64,
    /// What it costs that the pen slips where it comes down or is lifted: this, times the way of the slip
    /// and how far it leads away.
    pub slip: f64,
    /// So far (mm on the glass) a hand draws lying still. In a larger drawing it slips no farther.
    pub reach: f64,
    /// What it costs to go on straight over the end of a closed line, ...
    pub over: f64,
    /// ... and how much more the farther it goes, times the square.
    pub over_far: f64,
    /// What the gap of a closed line costs, times its square.
    pub gap: f64,
    /// How far a corner may be off where a closed line begins and ends.
    pub seam: f64,
    /// How far the side may be off that goes over this place, as a share of that.
    pub seam_side: f64,
    /// A closed line is more likely than an open one that ends where it begins, by this price.
    pub closed: f64,
    /// The price of being round, over that of the numbers.
    pub round: f64,
    /// On something round a hand is off in another direction after each such angle. So a long arc has as
    /// many parts, where a straight piece has one.
    pub swing: f64,
    /// What being off in place and in direction counts for arcs and ellipses. The direction tells a circle
    /// from a polygon with many corners.
    pub round_off: f64,
    pub round_aimed: f64,
    /// How far a hand is off that goes back over a line, as a share of the way it does.
    pub again: f64,
    /// The price of the head of an arrow, and how far a hand is off its barbs, as a share of the longer one:
    /// they are drawn in passing.
    pub head: f64,
    pub barb: f64,
    /// The price of a number that follows from others, ...
    pub same: f64,
    /// ... and how far off that a direction and a length may be.
    pub same_angle: f64,
    pub same_length: f64,
    /// A hand may be rougher than usual. What it costs: this, times the square of the logarithm.
    pub rougher: f64,
    /// Nothing explains the line when it is off so many times farther than usual, squared.
    pub unlike: f64,
}

pub(super) const HAND: Hand = Hand {
    steady: 0.012,
    floor: 0.012,
    glass: 0.15,
    straight: 1.9,
    aim: 0.12,
    aim_short: 0.015,
    aimed: 0.5,
    detour: 0.05,
    place: 0.028,
    trim: 0.11,
    trim_most: 0.108,
    trimmed: 0.1,
    fillet: 0.137,
    fillet_side: 0.0,
    cap: 1.5,
    rounded: 0.75,
    shallow: 11.0,
    shallow_at: 0.45,
    smooth: 1.0,
    piece: 0.07,
    tiny: 3.0,
    tiny_at: 0.0675,
    bend: 3.0,
    flat: 27.0,
    flat_at: 0.04,
    curve: 2.4,
    side: 2.3,
    node: 0.4,
    curve_off: 0.4,
    curve_aimed: 0.18,
    astray: 1.3,
    bow: 0.06,
    same_way: 0.03,
    tip: 0.065,
    crisp: 0.2,
    goes_on: 0.8,
    slip: 165.0,
    reach: 40.0,
    over: 0.057,
    over_far: 40.0,
    gap: 34.0,
    seam: 0.037,
    seam_side: 0.26,
    closed: -2.7,
    round: -2.0,
    swing: 0.8,
    round_off: 0.5,
    round_aimed: 0.5,
    again: 0.04,
    head: 1.0,
    barb: 0.07,
    same: 0.12,
    same_angle: 0.08,
    same_length: 0.0675,
    rougher: 4.05,
    unlike: 20.0,
};
