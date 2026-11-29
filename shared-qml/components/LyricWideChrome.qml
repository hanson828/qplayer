import QtQuick
import miuix.Core
import design
import "."

// Bottom chrome band for landscape full-width lyric mode. Split out from
// LyricOverlay.qml to keep that component well below qml4j's 64 KB constructor limit.
Item {
    id: wideChrome
    objectName: "lyricWideChrome"

    property bool landscape: false
    property real fullWidthK: 0
    property bool animating: false
    property color chromeFg: "#FFFFFFFF"
    property color chromeFgSecondary: "#B3FFFFFF"
    property color chromeFgTertiary: "#80FFFFFF"

    function fmt(ms) {
        if (ms <= 0) return "0:00";
        var s = Math.floor(ms / 1000), m = Math.floor(s / 60), r = s % 60;
        return m + ":" + (r < 10 ? "0" + r : r);
    }

    readonly property real k: fullWidthK
    visible: landscape && k > 0.005
    anchors.left: parent.left
    anchors.right: parent.right
    height: 152
    y: parent.height - height * k

    MarqueeText {
        id: wTitle
        anchors.left: parent.left
        anchors.leftMargin: 28
        anchors.top: parent.top
        anchors.topMargin: 18
        width: Math.max(140, parent.width * 0.24)
        text: player.title
        textColor: wideChrome.chromeFg
        fontSize: Ui.textTitle2
        fontWeight: Ui.weightBold
    }
    MarqueeText {
        id: wArtist
        anchors.left: wTitle.left
        anchors.top: wTitle.bottom
        anchors.topMargin: 3
        width: wTitle.width
        text: player.artist
        textColor: wideChrome.chromeFgSecondary
        fontSize: Ui.textCallout
    }
    MouseArea {
        anchors.fill: wArtist
        enabled: player.playingArtistIdsCsv !== "" || player.playingArtistId !== 0
        hoverEnabled: enabled
        cursorShape: Qt.PointingHandCursor
        onClicked: player.openPlayingArtist()
    }

    LyricTransportRow {
        id: wTransport
        objectName: "lyricWideTransport"
        anchors.left: parent.left
        anchors.leftMargin: 28
        anchors.right: parent.right
        anchors.rightMargin: 28
        anchors.top: parent.top
        anchors.topMargin: 16
        opacity: wideChrome.animating ? 0 : 1
        gap: 20
    }

    Text {
        anchors.right: parent.right
        anchors.rightMargin: 28
        anchors.verticalCenter: wTransport.verticalCenter
        text: wideChrome.fmt(player.positionMs) + " / " + wideChrome.fmt(player.durationMs)
        color: wideChrome.chromeFgTertiary
        font.pixelSize: Ui.textCaption
    }

    LyricProgress {
        id: wProgress
        objectName: "lyricWideProgress"
        anchors.left: parent.left
        anchors.leftMargin: 28
        anchors.right: parent.right
        anchors.rightMargin: 28
        anchors.bottom: parent.bottom
        anchors.bottomMargin: 30
        wavy: settings.value("lyricProgressStyle") === 0
        visible: player.lyricSlide > 0.001 && wideChrome.landscape && wideChrome.fullWidthK > 0.005
        indeterminate: player.loading
        value: player.lyricProgress
    }
    MouseArea {
        anchors.fill: wProgress
        anchors.topMargin: -12
        anchors.bottomMargin: -12
        onPressed: if (player.durationMs > 0)
                       player.seek(Math.round(mouseX / width * player.durationMs))
        onPositionChanged: if (pressed && player.durationMs > 0)
                               player.seek(Math.round(Math.max(0, Math.min(width, mouseX)) / width * player.durationMs))
    }
}
