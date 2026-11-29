import QtQuick
import miuix.Core
import design
import "."

// Local song-comments panel rendered inside LyricOverlay so the compositor's
// lyricChrome subtree owns it cleanly while the lyric page covers the scene.
// Portrait opens as a bottom sheet; landscape docks as a floating right sheet.
Item {
    id: panel
    objectName: "songCommentsPanel"

    property bool open: false
    property bool landscape: false
    property real topPad: 12
    signal dismissRequested()

    property real k: 0
    readonly property bool active: panel.open || panel.k > 0.001

    visible: active
    enabled: active

    NumberAnimation {
        id: slideIn
        target: panel
        property: "k"
        to: 1
        duration: 220
        easing.type: Easing.OutCubic
    }
    NumberAnimation {
        id: slideOut
        target: panel
        property: "k"
        to: 0
        duration: 160
        easing.type: Easing.InCubic
    }
    onOpenChanged: {
        if (panel.open) {
            commentScroll.contentY = 0
            slideOut.stop()
            slideIn.restart()
        } else {
            slideIn.stop()
            slideOut.restart()
        }
    }

    Rectangle {
        id: scrim
        objectName: "songCommentsScrim"
        anchors.fill: parent
        color: "#000000"
        opacity: 0.45 * panel.k
        MouseArea {
            anchors.fill: parent
            onClicked: panel.dismissRequested()
        }
    }

    readonly property real sheetW: panel.landscape
        ? Math.min(460, Math.max(320, panel.width * 0.44))
        : panel.width
    readonly property real sheetH: panel.landscape
        ? Math.max(240, panel.height - panel.topPad - 24)
        : Math.min(panel.height - panel.topPad - 24, Math.max(320, panel.height * 0.76))
    readonly property real restX: panel.landscape ? (panel.width - sheetW - 12) : 0
    readonly property real restY: panel.landscape
        ? (panel.topPad + Math.max(0, (panel.height - panel.topPad - 12 - sheetH) / 2))
        : (panel.height - sheetH)

    Rectangle {
        id: card
        objectName: "songCommentsCard"
        x: panel.landscape ? (panel.restX + (panel.width - panel.restX + 12) * (1 - panel.k)) : 0
        y: panel.landscape ? panel.restY : (panel.height - height * panel.k)
        width: panel.sheetW
        height: panel.sheetH
        radius: Ui.radiusXl
        bottomLeftRadius: panel.landscape ? Ui.radiusXl : 0
        bottomRightRadius: panel.landscape ? Ui.radiusXl : 0
        color: Ui.background
        clip: true

        // Swallow taps on empty panel surface so they don't dismiss through scrim.
        MouseArea { anchors.fill: parent }

        // Header band
        Item {
            id: header
            anchors.top: parent.top
            anchors.left: parent.left
            anchors.right: parent.right
            height: 64

            Text {
                id: headerTitle
                x: 20
                y: player.songCommentsTotal >= 0 ? 12 : (parent.height - implicitHeight) / 2
                width: Math.max(0, sortRow.x - x - 12)
                text: i18n.t("lyric.comments.title")
                color: Ui.textPrimary
                font.pixelSize: Ui.textHeadline
                font.weight: Ui.weightBold
                elide: Text.ElideRight
            }

            Text {
                objectName: "songCommentsCount"
                visible: player.songCommentsTotal >= 0
                x: 20
                y: headerTitle.y + headerTitle.implicitHeight + 2
                width: headerTitle.width
                text: i18n.t("lyric.comments.count", player.songCommentsTotal)
                color: Ui.textSecondary
                font.pixelSize: Ui.textMicro
                elide: Text.ElideRight
            }

            Row {
                id: sortRow
                anchors.right: closeBtn.left
                anchors.rightMargin: 8
                anchors.verticalCenter: parent.verticalCenter
                spacing: 6
                visible: player.songCommentsSupportsLatest

                Rectangle {
                    objectName: "songCommentsHotTab"
                    width: hotLabel.implicitWidth + 20
                    height: 30
                    radius: 15
                    color: player.songCommentsSort !== "latest" ? Ui.accentSoft : Ui.surfaceRaised
                    Text {
                        id: hotLabel
                        x: (parent.width - implicitWidth) / 2
                        y: (parent.height - implicitHeight) / 2
                        text: i18n.t("lyric.comments.hot")
                        color: player.songCommentsSort !== "latest" ? Ui.accent : Ui.textSecondary
                        font.pixelSize: Ui.textCaption
                        font.weight: Ui.weightBold
                    }
                    MouseArea {
                        anchors.fill: parent
                        cursorShape: Qt.PointingHandCursor
                        onClicked: player.setSongCommentsSort("hot")
                    }
                }

                Rectangle {
                    objectName: "songCommentsLatestTab"
                    width: latestLabel.implicitWidth + 20
                    height: 30
                    radius: 15
                    color: player.songCommentsSort === "latest" ? Ui.accentSoft : Ui.surfaceRaised
                    Text {
                        id: latestLabel
                        x: (parent.width - implicitWidth) / 2
                        y: (parent.height - implicitHeight) / 2
                        text: i18n.t("lyric.comments.latest")
                        color: player.songCommentsSort === "latest" ? Ui.accent : Ui.textSecondary
                        font.pixelSize: Ui.textCaption
                        font.weight: Ui.weightBold
                    }
                    MouseArea {
                        anchors.fill: parent
                        cursorShape: Qt.PointingHandCursor
                        onClicked: player.setSongCommentsSort("latest")
                    }
                }
            }

            IconButton {
                id: closeBtn
                objectName: "songCommentsCloseBtn"
                anchors.right: parent.right
                anchors.rightMargin: 12
                anchors.verticalCenter: parent.verticalCenter
                type: "standard"
                icon: "close"
                contentColor: Ui.textPrimary
                onClicked: panel.dismissRequested()
            }

            Rectangle {
                anchors.left: parent.left
                anchors.right: parent.right
                anchors.bottom: parent.bottom
                height: 1
                color: Ui.hairline
            }
        }

        // Body area
        Item {
            id: body
            anchors.top: header.bottom
            anchors.left: parent.left
            anchors.right: parent.right
            anchors.bottom: parent.bottom

            CircularProgress {
                anchors.horizontalCenter: parent.horizontalCenter
                anchors.verticalCenter: parent.verticalCenter
                width: 40
                height: 40
                indeterminate: true
                visible: player.songCommentsLoading
            }

            Column {
                anchors.left: parent.left
                anchors.right: parent.right
                anchors.verticalCenter: parent.verticalCenter
                anchors.leftMargin: 28
                anchors.rightMargin: 28
                spacing: 12
                visible: !player.songCommentsLoading && player.songCommentsError !== ""

                Text {
                    width: parent.width
                    horizontalAlignment: Text.AlignHCenter
                    wrapMode: Text.Wrap
                    text: player.songCommentsError
                    color: Ui.textSecondary
                    font.pixelSize: Ui.textCallout
                }

                Button {
                    anchors.horizontalCenter: parent.horizontalCenter
                    type: "filledTonal"
                    text: i18n.t("lyric.comments.retry")
                    onClicked: player.reloadSongComments()
                }
            }

            Text {
                anchors.left: parent.left
                anchors.right: parent.right
                anchors.verticalCenter: parent.verticalCenter
                anchors.leftMargin: 28
                anchors.rightMargin: 28
                horizontalAlignment: Text.AlignHCenter
                wrapMode: Text.Wrap
                text: i18n.t("lyric.comments.empty")
                color: Ui.textSecondary
                font.pixelSize: Ui.textBody
                visible: !player.songCommentsLoading
                         && player.songCommentsError === ""
                         && (!player.songComments || player.songComments.length === 0)
            }

            Flickable {
                id: commentScroll
                objectName: "songCommentsList"
                anchors.fill: parent
                clip: true
                flickableDirection: Flickable.VerticalFlick
                contentWidth: width
                contentHeight: commentColumn.implicitHeight + (panel.landscape ? 20 : settings.bottomInset + 20)
                visible: !player.songCommentsLoading
                         && player.songCommentsError === ""
                         && player.songComments && player.songComments.length > 0

                Column {
                    id: commentColumn
                    width: commentScroll.width
                    spacing: 0

                    Repeater {
                        model: panel.active ? player.songComments : []

                        SongCommentRow {
                            width: commentColumn.width
                            comment: modelData
                            rowIndex: index
                        }
                    }

                    Item {
                        width: commentColumn.width
                        height: 68
                        visible: player.songCommentsHasMore || player.songCommentsLoadingMore

                        Button {
                            anchors.centerIn: parent
                            type: "filledTonal"
                            enabled: !player.songCommentsLoadingMore
                            text: player.songCommentsLoadingMore
                                ? i18n.t("lyric.comments.loading")
                                : i18n.t("lyric.comments.loadMore")
                            onClicked: player.loadMoreSongComments()
                        }
                    }
                }
            }
        }
    }
}
