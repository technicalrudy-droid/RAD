//! Shared minimal square-pixel glyph grids matching `:core-protocol`'s `PixelGlyphs`.

/// 9x9 diagonal pixel edit pen (corner affordance on CH / ID buttons).
pub const EDIT_PEN: &[&str] = &[
    "......##.",
    ".....####",
    "....###.#",
    "...###...",
    "..###....",
    ".###.....",
    "###......",
    "##.......",
    "####.....",
];

/// 7x7 pixel X used for delete buttons inside the CHANNELS / IDS overlay.
pub const CLOSE_X: &[&str] = &[
    "#.....#",
    ".#...#.",
    "..#.#..",
    "...#...",
    "..#.#..",
    ".#...#.",
    "#.....#",
];
