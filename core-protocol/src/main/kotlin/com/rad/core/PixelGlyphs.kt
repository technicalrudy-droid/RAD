package com.rad.core

/**
 * Shared square-pixel glyph bitmap definitions using plain `List<String>` grids
 * (zero Compose / Android SDK dependencies) so Android and Desktop share one source.
 * `'#'` marks a filled pixel cell; `'.'` marks empty space.
 */
object PixelGlyphs {

    // 8x8 hash / channel grid glyph
    val CHANNEL_HASH: List<String> = listOf(
        "..#..#..",
        "..#..#..",
        "########",
        "..#..#..",
        "..#..#..",
        "########",
        "..#..#..",
        "..#..#..",
    )

    // 8x8 operator badge / person silhouette
    val USER_BADGE: List<String> = listOf(
        "..####..",
        "..#..#..",
        "..####..",
        "........",
        ".######.",
        "#......#",
        "#..##..#",
        "########",
    )

    // 8x8 antenna + waves for AUTO mode
    val LINK_AUTO: List<String> = listOf(
        "#..##..#",
        ".#.##.#.",
        "...##...",
        "...##...",
        "..####..",
        ".##..##.",
        ".#.##.#.",
        "###..###",
    )

    // 8x8 Wi-Fi arc bars for WIFI mode
    val LINK_WIFI: List<String> = listOf(
        ".######.",
        "#......#",
        "..####..",
        ".#....#.",
        "...##...",
        "........",
        "...##...",
        "...##...",
    )

    // 8x8 connected nodes for MESH mode
    val LINK_MESH: List<String> = listOf(
        "##....##",
        "##.##.##",
        "...##...",
        "..####..",
        "..####..",
        "...##...",
        "##.##.##",
        "##....##",
    )

    // 8x8 beacon pulse for BLE mode
    val LINK_BLE: List<String> = listOf(
        "...##...",
        "...#.#..",
        ".#.#..#.",
        "..##.#..",
        "..##.#..",
        ".#.#..#.",
        "...#.#..",
        "...##...",
    )

    // 16x20 crisp upright pixel handheld walkie-talkie echoing RAD launcher icon
    val WALKIE_RADIO: List<String> = listOf(
        "............##..",
        "............##..",
        "............##..",
        "............##..",
        "............##..",
        "............##..",
        "...##.##...####.",
        "..##############",
        "..##..........##",
        "..##..........##",
        "..##..........##",
        "..##############",
        "..##.##..####.##",
        "..###.#..#..#.##",
        "..##.##..####.##",
        "..##############",
        "..##..........##",
        "..##############",
        "..##..........##",
        "..##############",
    )

    // 12x12 microphone glyph for TX LIVE
    val MIC: List<String> = listOf(
        "....####....",
        "...######...",
        "...######...",
        "...######...",
        "...######...",
        ".#..####..#.",
        ".#...##...#.",
        "..###..###..",
        ".....##.....",
        ".....##.....",
        "...######...",
        "...######...",
    )

    // 12x12 crossed-out mic for BLE PING ONLY
    val MIC_OFF: List<String> = listOf(
        "#...####....",
        ".#.######...",
        "..#.#.###...",
        "...#.####...",
        "...##.###...",
        ".#..####..#.",
        ".#...##.#.#.",
        "..###..#.#..",
        ".....##..#..",
        ".....##...#.",
        "...######..#",
        "...######...",
    )

    // 12x12 speaker cone with sound waves for RX voice
    val SPEAKER_WAVES: List<String> = listOf(
        ".....##...#.",
        "....###....#",
        "...####..#.#",
        ".######..#.#",
        ".######.#..#",
        ".######.#..#",
        ".######.#..#",
        ".######..#.#",
        "...####..#.#",
        "....###....#",
        ".....##...#.",
        "............",
    )

    // 12x12 pixel bell for PING / RING idle
    val BELL: List<String> = listOf(
        ".....##.....",
        "...######...",
        "..##....##..",
        "..##....##..",
        "..##....##..",
        "..##....##..",
        ".##......##.",
        ".##########.",
        "############",
        "............",
        "....####....",
        ".....##.....",
    )

    // 12x12 alert triangle with crisp hollow interior + exclamation mark
    val ALERT: List<String> = listOf(
        ".....##.....",
        "....#..#....",
        "....#..#....",
        "...#.##.#...",
        "...#.##.#...",
        "..#..##..#..",
        "..#..##..#..",
        ".#...##...#.",
        ".#........#.",
        "#....##....#",
        "#..........#",
        "############",
    )

    // 8x8 solid stop square
    val STOP_SQUARE: List<String> = listOf(
        "########",
        "########",
        "##....##",
        "##.##.##",
        "##.##.##",
        "##....##",
        "########",
        "########",
    )

    // 8x8 crisp check for ACK confirmation
    val CHECK: List<String> = listOf(
        ".......#",
        "......##",
        ".....###",
        "#...###.",
        "##.###..",
        ".####...",
        "..##....",
        "........",
    )

    // 8x8 solid indicator square for ARMED
    val SOLID_SQUARE: List<String> = listOf(
        "########",
        "########",
        "########",
        "########",
        "########",
        "########",
        "########",
        "########",
    )

    // 12x12 muted speaker with X
    val SPEAKER_MUTED: List<String> = listOf(
        ".....##.....",
        "....###.#..#",
        "...####..##.",
        ".######..##.",
        ".######.#..#",
        ".######.....",
        ".######.#..#",
        ".######..##.",
        "...####..##.",
        "....###.#..#",
        ".....##.....",
        "............",
    )

    // 12x12 wrench / warning glyph for radio off / permission fix
    val WARN_FIX: List<String> = listOf(
        ".....##.....",
        "....#..#....",
        "...#.##.#...",
        "...#.##.#...",
        "..#..##..#..",
        "..#..##..#..",
        ".#...##...#.",
        ".#...##...#.",
        "#..........#",
        "#....##....#",
        "#..........#",
        "############",
    )

    // 4x4 tiny pixel dot (e.g. MQ indicator dot)
    val PIXEL_DOT: List<String> = listOf(
        "####",
        "####",
        "####",
        "####",
    )

    // 9x9 crisp diagonal pixel edit pen (corner affordance on CH / ID buttons)
    val EDIT_PEN: List<String> = listOf(
        "......##.",
        ".....####",
        "....###.#",
        "...###...",
        "..###....",
        ".###.....",
        "###......",
        "##.......",
        "####.....",
    )

    // 7x7 crisp pixel X for delete buttons inside slot overlay
    val CLOSE_X: List<String> = listOf(
        "#.....#",
        ".#...#.",
        "..#.#..",
        "...#...",
        "..#.#..",
        ".#...#.",
        "#.....#",
    )
}
