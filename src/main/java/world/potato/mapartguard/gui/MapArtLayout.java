package world.potato.mapartguard.gui;

// Generated alongside the CraftEngine textures by build_assets.py.
final class MapArtLayout {
    enum Face {
        HOME('\uE100', '\uE100'),
        OWN('\uE101', '\uE102'),
        AUTHORS('\uE103', '\uE104'),
        SHARED('\uE105', '\uE106'),
        TRUSTED('\uE107', '\uE108'),
        DETAIL_OWNER('\uE109', '\uE109'),
        DETAIL_SHARED('\uE10A', '\uE10A'),
        INSTRUCTIONS('\uE10B', '\uE10B'),
        TRUST_CONFIRM('\uE10C', '\uE10C');
        final char glyph;
        final char emptyGlyph;
        Face(char glyph, char emptyGlyph) {
            this.glyph = glyph;
            this.emptyGlyph = emptyGlyph;
        }
    }

    enum Button {
        WORLD_BACK(45, 5, 1),
        BACK(45, 5, 1),
        CLOSE(50, 4, 1),
        PREVIOUS(45, 2, 1),
        LIST_BACK(47, 3, 1),
        NEXT(50, 2, 1),
        LIST_CLOSE(52, 2, 1),
        WORK_INFO(0, 9, 2),
        OWN(0, 5, 2),
        SHARED(5, 4, 2),
        TRUSTED(18, 5, 2),
        ADD_TRUST(23, 4, 2),
        GUIDE(36, 5, 1),
        COMMANDS(41, 4, 1),
        TELEPORT_OWNER(18, 5, 3),
        RENAME(23, 4, 3),
        TELEPORT_SHARED(18, 9, 3),
        GUIDE_SUBMIT(0, 5, 2),
        GUIDE_CREATE(5, 4, 2),
        GUIDE_COPY(18, 5, 2),
        GUIDE_TRUST(23, 4, 2),
        GUIDE_RULES(36, 5, 1),
        KEEP_TRUST(27, 5, 2),
        REVOKE_TRUST(32, 4, 2);
        final int slot;
        final int width;
        final int rows;
        Button(int slot, int width, int rows) {
            this.slot = slot;
            this.width = width;
            this.rows = rows;
        }
    }
}
