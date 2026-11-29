import QtQuick
import miuix.Core
import design
import "."
import "../components"

// Drill-in artist: round-avatar hero, expandable "About" bio, and a 2-tab
// switcher between "All songs" (windowed list with incremental pagination)
// and "Albums" (windowed grid) inside one Flickable with RouteHeader overlay.
Rectangle {
    id: page
    property real bottomContentInset: 0
    signal back()
    color: Ui.background

    property bool loadingWatch: player.artistLoading
    onLoadingWatchChanged: if (player.artistLoading) {
        scroller.contentY = 0
        page.bioExpanded = false
        page.activeTab = 0
        page.songsPage = 0
        page.pendingNextSongsPage = false
    }

    // Swallow taps on empty areas so they don't reach the page beneath.
    MouseArea { anchors.fill: parent }

    readonly property real gutter: Ui.gutter(page.width)
    readonly property bool compact: page.width < Ui.compactMax
    property real gap: page.compact ? 12 : 16
    property real rowH: Ui.rowHeight
    property real sectionH: 44
    property bool bioExpanded: false
    property int activeTab: 0
    readonly property int topPreview: 5
    readonly property int songsPageSize: 5
    property int songsPage: 0
    property bool pendingNextSongsPage: false

    property var visibleAlbums: player.openSourceArtistId !== ""
                                ? player.sourceArtistAlbums : player.artistAlbums
    property var visibleSongs: player.openSourceArtistId !== ""
                               ? player.sourceArtistSongs : player.artistSongs
    property int albumCount: visibleAlbums ? visibleAlbums.length : 0
    property int songCount: visibleSongs ? visibleSongs.length : 0
    property int totalSongCount: player.openSourceArtistId !== ""
        ? Math.max(player.artistTotalSongCount, page.songCount)
        : page.songCount
    readonly property string heroMeta: (page.albumCount > 0 || page.totalSongCount > 0)
                                       ? i18n.t("artist.counts", page.albumCount, page.totalSongCount) : ""

    // ---- Vertical rhythm (content coordinates) -----------------------------------
    // Two invisible probes (same width/font as the real bio Text) compare a
    // 3-line-capped render against the unclamped one — measure, don't guess.
    property real bioWidth: Math.max(0, Math.min(Ui.readableMax, width - 2 * gutter))
    property bool hasBio: player.artistBriefDesc !== ""
    property bool bioOverflows: bioFullProbe.contentHeight > bioCappedProbe.contentHeight + 1
    property real bioHdrY: hero.preferredHeight + 8
    property real bioTextY: bioHdrY + sectionH
    property real bioH: !hasBio ? 0
        : (bioExpanded ? bioFullProbe.contentHeight : bioCappedProbe.contentHeight)
    property real bioBottom: hasBio ? bioTextY + bioH + 24 : hero.preferredHeight + 8

    property int shownTopSongs: Math.min(songCount, topPreview)
    property real topSongsHdrY: bioBottom
    property real topSongsTop: topSongsHdrY + (songCount > 0 ? sectionH : 0)
    property real topSongsBottom: topSongsTop + shownTopSongs * rowH + (songCount > 0 ? 20 : 0)

    property real tabBarY: topSongsBottom
    property real contentTop: (songCount > 0 || albumCount > 0) ? (tabBarY + 52) : tabBarY
    property int songsTotalPages: Math.max(1, Math.ceil(page.totalSongCount / page.songsPageSize))
    property int songsLoadedPages: Math.max(1, Math.ceil(page.songCount / page.songsPageSize))
    property int currentSongsPage: Math.min(page.songsPage, Math.max(0, page.songsLoadedPages - 1))
    property int pageSongStart: page.currentSongsPage * page.songsPageSize
    property int pageSongCount: Math.max(0, Math.min(page.songsPageSize, page.songCount - page.pageSongStart))
    property real paginationBandH: (page.activeTab === 0 && (page.songsTotalPages > 1 || player.artistSongsHasMore || player.artistSongsLoadingMore)) ? 60 : 0

    property int songCountWatch: page.songCount
    onSongCountWatchChanged: if (page.pendingNextSongsPage && page.songsPage + 1 < page.songsLoadedPages) {
        page.songsPage = page.songsPage + 1
        page.pendingNextSongsPage = false
    }
    property bool loadingMoreWatch: player.artistSongsLoadingMore
    onLoadingMoreWatchChanged: if (!player.artistSongsLoadingMore && page.pendingNextSongsPage) {
        if (page.songsPage + 1 < page.songsLoadedPages) {
            page.songsPage = page.songsPage + 1
        }
        page.pendingNextSongsPage = false
    }

    property real minAlbumTile: page.compact ? 132 : 160
    property int albumCols: Math.max(2, Math.floor((width - 2 * gutter + gap) / (minAlbumTile + gap)))
    property real albumTile: (width - 2 * gutter - (albumCols - 1) * gap) / albumCols
    // The card owns its caption height; read it from an unpainted probe.
    property real albumCardH: albumProbe.height
    property real albumStep: albumCardH + gap
    property real albumsGridH: albumCount > 0 ? Math.ceil(albumCount / albumCols) * albumStep : 0
    property real contentBottom: page.activeTab === 0
        ? (contentTop + pageSongCount * rowH + paginationBandH + 24)
        : (contentTop + albumsGridH + 24)

    AlbumCard {
        id: albumProbe
        visible: false
        tile: page.albumTile
    }

    // RouteHeader title fades in as the hero title slides under it.
    readonly property real heroTitleBottom: hero.compact
        ? hero.topInset + 8 + hero.coverSize + 18 + hero.titleLine * 2
        : hero.topInset + 8 + hero.coverSize - Ui.iconButton - 18
          - (page.heroMeta.length > 0 ? 20 : 0)
    readonly property real titleProgress: player.artistLoading ? 1
        : Math.max(0, Math.min(1, (scroller.contentY - (page.heroTitleBottom - Ui.headerHeight - 16)) / 28))

    Flickable {
        id: scroller
        anchors.fill: parent
        visible: opacity > 0.01
        opacity: player.artistLoading ? 0 : 1
        Behavior on opacity { NumberAnimation { duration: 260; easing.type: Easing.OutCubic } }
        clip: true
        contentWidth: width
        contentHeight: page.contentBottom + page.bottomContentInset

        Item {
            width: scroller.width
            height: scroller.contentHeight
            cachedLayout: true

            HeroHeader {
                id: hero
                width: parent.width
                coverSource: player.artistCoverPath
                coverIcon: "person"
                round: true
                kind: i18n.t("detail.kind.artist")
                title: player.artistName
                meta: page.heroMeta

                Button {
                    objectName: "artistPlayTopButton"
                    type: "filled"
                    icon: "play_arrow"
                    text: i18n.t("list.playAll")
                    cornerRadius: Ui.radiusFull
                    verticalPadding: 8
                    horizontalPadding: 20
                    enabled: page.songCount > 0
                    onClicked: player.playArtistSong(0)
                }
            }

            // ---- About ----------------------------------------------------------
            SectionHeader {
                visible: page.hasBio
                x: page.gutter
                y: page.bioHdrY
                width: page.bioWidth
                title: i18n.t("detail.bio")
                actionText: page.bioOverflows
                            ? i18n.t(page.bioExpanded ? "common.collapse" : "common.expand") : ""
                onActionRequested: page.bioExpanded = !page.bioExpanded
            }
            // Hidden measuring probes — never painted.
            Text {
                id: bioFullProbe
                visible: false
                width: page.bioWidth
                text: player.artistBriefDesc
                wrapMode: Text.WrapAnywhere
                font.pixelSize: Ui.textCallout
            }
            Text {
                id: bioCappedProbe
                visible: false
                width: page.bioWidth
                text: player.artistBriefDesc
                wrapMode: Text.WrapAnywhere
                maximumLineCount: 3
                elide: Text.ElideRight
                font.pixelSize: Ui.textCallout
            }
            Text {
                objectName: "artistBio"
                visible: page.hasBio
                x: page.gutter
                y: page.bioTextY
                width: page.bioWidth
                text: player.artistBriefDesc
                // WrapAnywhere, not WordWrap: a long CJK run with no break point
                // overflowed instead of wrapping.
                wrapMode: Text.WrapAnywhere
                maximumLineCount: page.bioExpanded ? 9999 : 3
                elide: page.bioExpanded ? Text.ElideNone : Text.ElideRight
                color: Ui.textSecondary
                font.pixelSize: Ui.textCallout
            }
            MouseArea {
                x: page.gutter
                y: page.bioTextY
                width: page.bioWidth
                height: page.bioH
                enabled: page.bioOverflows
                onClicked: page.bioExpanded = !page.bioExpanded
            }

            // ---- Top songs -------------------------------------------------------
            SectionHeader {
                visible: page.songCount > 0
                x: page.gutter
                y: page.topSongsHdrY
                width: parent.width - 2 * page.gutter
                title: i18n.t("artist.topSongs")
            }
            Repeater {
                model: page.visible ? page.visibleSongs : null
                windowStart: 0
                windowCount: page.shownTopSongs
                SongRow {
                    width: scroller.width
                    height: page.rowH
                    y: page.topSongsTop + index * page.rowH
                    contentInset: page.gutter
                    rowTitle: modelData.name
                    rowArtist: modelData.artist
                    rowArtistId: modelData.artistMediaId || modelData.artistId || 0
                    rowArtistIdsCsv: modelData.artistIdsCsv || ""
                    rowArtistNamesCsv: modelData.artistNamesCsv || ""
                    coverThumbPath: modelData.coverThumbPath || ""
                    durationMs: modelData.durationMs || 0
                    highlighted: player.currentMediaId !== ""
                                 && ("" + (modelData.mediaId || modelData.id)) === player.currentMediaId
                    song: modelData
                    sharedMenu: artistSongMenu
                    onActivated: player.playArtistSong(index)
                }
            }

            // ---- Tab bar (All songs | Albums) ------------------------------------
            Row {
                visible: Boolean(page.songCount > 0 || page.albumCount > 0)
                x: page.gutter
                y: page.tabBarY
                height: 44
                spacing: 8

                Button {
                    objectName: "artistSongsTabButton"
                    type: page.activeTab === 0 ? "filledTonal" : "text"
                    text: page.totalSongCount > 0
                          ? i18n.t("artist.allSongsTab", page.totalSongCount)
                          : i18n.t("artist.allSongs")
                    cornerRadius: Ui.radiusFull
                    verticalPadding: 8
                    horizontalPadding: 18
                    onClicked: {
                        page.activeTab = 0
                        if (scroller.contentY > page.tabBarY) scroller.contentY = page.tabBarY
                    }
                }

                Button {
                    objectName: "artistAlbumsTabButton"
                    type: page.activeTab === 1 ? "filledTonal" : "text"
                    text: page.albumCount > 0
                          ? i18n.t("artist.albumsTab", page.albumCount)
                          : i18n.t("artist.albums")
                    cornerRadius: Ui.radiusFull
                    verticalPadding: 8
                    horizontalPadding: 18
                    onClicked: {
                        page.activeTab = 1
                        if (scroller.contentY > page.tabBarY) scroller.contentY = page.tabBarY
                    }
                }
            }

            // ---- All songs (Tab 0) -----------------------------------------------
            Repeater {
                model: (page.visible && page.activeTab === 0) ? page.visibleSongs : null
                windowStart: page.pageSongStart
                windowCount: page.pageSongCount
                SongRow {
                    width: scroller.width
                    height: page.rowH
                    y: page.contentTop + (index - page.pageSongStart) * page.rowH
                    contentInset: page.gutter
                    rowTitle: modelData.name
                    rowArtist: modelData.artist
                    rowArtistId: modelData.artistMediaId || modelData.artistId || 0
                    rowArtistIdsCsv: modelData.artistIdsCsv || ""
                    rowArtistNamesCsv: modelData.artistNamesCsv || ""
                    coverThumbPath: modelData.coverThumbPath || ""
                    durationMs: modelData.durationMs || 0
                    highlighted: player.currentMediaId !== ""
                                 && ("" + (modelData.mediaId || modelData.id)) === player.currentMediaId
                    song: modelData
                    sharedMenu: artistSongMenu
                    onActivated: player.playArtistSong(index)
                }
            }
            Item {
                visible: Boolean(page.activeTab === 0 && (page.songsTotalPages > 1 || player.artistSongsHasMore || player.artistSongsLoadingMore))
                x: page.gutter
                y: page.contentTop + page.pageSongCount * page.rowH + 12
                width: parent.width - 2 * page.gutter
                height: 44

                Row {
                    anchors.centerIn: parent
                    spacing: 12

                    Button {
                        objectName: "artistSongsPrevPageButton"
                        type: "filledTonal"
                        icon: "chevron_left"
                        text: i18n.t("artist.prevPage")
                        cornerRadius: Ui.radiusFull
                        verticalPadding: 8
                        horizontalPadding: 14
                        enabled: page.currentSongsPage > 0
                        onClicked: {
                            page.pendingNextSongsPage = false
                            page.songsPage = Math.max(0, page.currentSongsPage - 1)
                        }
                    }

                    Text {
                        anchors.verticalCenter: parent.verticalCenter
                        text: player.artistSongsLoadingMore
                              ? i18n.t("artist.loadingMore")
                              : i18n.t("artist.pageIndicator", page.currentSongsPage + 1, page.songsTotalPages)
                        color: Ui.textSecondary
                        font.pixelSize: Ui.textCallout
                    }

                    Button {
                        objectName: "artistSongsNextPageButton"
                        type: "filledTonal"
                        icon: "chevron_right"
                        text: i18n.t("artist.nextPage")
                        cornerRadius: Ui.radiusFull
                        verticalPadding: 8
                        horizontalPadding: 14
                        enabled: !player.artistSongsLoadingMore && (page.currentSongsPage + 1 < page.songsLoadedPages || player.artistSongsHasMore)
                        onClicked: {
                            if (page.currentSongsPage + 1 < page.songsLoadedPages) {
                                page.songsPage = page.currentSongsPage + 1
                            } else if (player.artistSongsHasMore) {
                                page.pendingNextSongsPage = true
                                player.loadMoreArtistSongs()
                            }
                        }
                    }
                }
            }
            SongContextMenu {
                id: artistSongMenu
                onClosed: if (menuRow) menuRow._menuArmed = false
            }

            // ---- Albums (Tab 1) --------------------------------------------------
            Repeater {
                model: (page.visible && page.activeTab === 1) ? page.visibleAlbums : null
                windowStart: Math.max(0, Math.min(
                    Math.max(0, Math.ceil(page.albumCount / page.albumCols) - Math.ceil(scroller.height / page.albumStep) - 3),
                    Math.floor((scroller.contentY - page.contentTop) / page.albumStep) - 1)) * page.albumCols
                windowCount: (Math.ceil(scroller.height / page.albumStep) + 3) * page.albumCols
                AlbumCard {
                    albumId: modelData.id
                    tile: page.albumTile
                    x: page.gutter + (index % page.albumCols) * (page.albumTile + page.gap)
                    y: page.contentTop + Math.floor(index / page.albumCols) * page.albumStep
                    name: modelData.name
                    count: modelData.trackCount
                    coverUrl: modelData.coverUrl
                    coverThumbPath: modelData.coverThumbPath || ""
                    onClicked: player.openMediaAlbum("" + modelData.id)
                }
            }
        }

        ViewportScrollBar {
            target: scroller
            y: scroller.contentY + Ui.headerHeight
            bottomInset: page.bottomContentInset + Ui.headerHeight
        }
    }

    LoadingIndicator {
        objectName: "detailLoadingIndicator"
        anchors.centerIn: parent
        visible: player.artistLoading
        running: player.artistLoading
    }

    // Header area: block taps from reaching hero controls scrolled underneath.
    MouseArea {
        width: page.width
        height: Ui.headerHeight
    }

    RouteHeader {
        width: page.width
        gutter: page.gutter
        title: player.artistName
        titleOpacity: page.titleProgress
        elevated: !player.artistLoading && page.titleProgress > 0.01
        onBack: page.back()
    }
}
