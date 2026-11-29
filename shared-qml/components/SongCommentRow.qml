import QtQuick
import miuix.Core
import design
import "."

// Single comment card row inside SongCommentsPanel. Split out to stay well
// under qml4j's 64 KB per-constructor bytecode limit.
Item {
    id: rowRoot
    property var comment: null
    property int rowIndex: 0
    cachedLayout: true
    implicitHeight: rowBody.y + rowBody.implicitHeight + 16

    CoverImage {
        id: avatar
        x: 20
        y: 14
        width: 34
        height: 34
        radius: 17
        crop: true
        explicitDecodeSize: 76
        deferMs: (rowRoot.rowIndex % 20) * 16
        icon: "person"
        iconSize: 18
        source: rowRoot.comment && rowRoot.comment.avatarUrl
            ? rowRoot.comment.avatarUrl : ""
    }

    Column {
        id: rowBody
        x: 66
        y: 14
        width: Math.max(0, rowRoot.width - 86)
        spacing: 6

        Item {
            width: parent.width
            height: Math.max(metaCol.implicitHeight, likeRow.implicitHeight)

            Column {
                id: metaCol
                width: Math.max(0, parent.width - (likeRow.visible ? likeRow.implicitWidth + 12 : 0))
                spacing: 2

                Text {
                    width: parent.width
                    text: rowRoot.comment && rowRoot.comment.author
                        ? rowRoot.comment.author : ""
                    color: Ui.textPrimary
                    font.pixelSize: Ui.textCallout
                    font.weight: Ui.weightBold
                    elide: Text.ElideRight
                }

                Text {
                    readonly property string timeStr: rowRoot.comment && rowRoot.comment.timeText
                        ? rowRoot.comment.timeText : ""
                    readonly property string ipStr: rowRoot.comment && rowRoot.comment.ipLocation
                        ? rowRoot.comment.ipLocation : ""
                    visible: timeStr !== "" || ipStr !== ""
                    width: parent.width
                    text: timeStr !== "" && ipStr !== ""
                        ? (timeStr + " · " + ipStr)
                        : (timeStr !== "" ? timeStr : ipStr)
                    color: Ui.textTertiary
                    font.pixelSize: Ui.textMicro
                    elide: Text.ElideRight
                }
            }

            Row {
                id: likeRow
                anchors.right: parent.right
                anchors.top: parent.top
                spacing: 4
                visible: rowRoot.comment !== null && rowRoot.comment.likeCount > 0

                Text {
                    anchors.verticalCenter: parent.verticalCenter
                    font.family: Theme.iconFont.name
                    font.pixelSize: 13
                    text: "thumb_up"
                    color: rowRoot.comment !== null && rowRoot.comment.liked
                        ? Ui.accent : Ui.textTertiary
                }

                Text {
                    anchors.verticalCenter: parent.verticalCenter
                    text: rowRoot.comment !== null ? String(rowRoot.comment.likeCount) : ""
                    color: rowRoot.comment !== null && rowRoot.comment.liked
                        ? Ui.accent : Ui.textTertiary
                    font.pixelSize: Ui.textMicro
                }
            }
        }

        Text {
            width: parent.width
            text: rowRoot.comment && rowRoot.comment.content
                ? rowRoot.comment.content : ""
            color: Ui.textPrimary
            font.pixelSize: Ui.textBody
            wrapMode: Text.Wrap
        }

        Rectangle {
            visible: rowRoot.comment !== null
                     && (rowRoot.comment.replyToContent !== ""
                         || rowRoot.comment.replyToAuthor !== "")
            width: parent.width
            implicitHeight: replyText.implicitHeight + 16
            radius: Ui.radiusSm
            color: Ui.surfaceRaised

            Text {
                id: replyText
                x: 10
                y: 8
                width: Math.max(0, parent.width - 20)
                wrapMode: Text.Wrap
                color: Ui.textSecondary
                font.pixelSize: Ui.textCaption
                text: {
                    var rAuthor = rowRoot.comment && rowRoot.comment.replyToAuthor
                        ? rowRoot.comment.replyToAuthor : ""
                    var rContent = rowRoot.comment && rowRoot.comment.replyToContent
                        ? rowRoot.comment.replyToContent : ""
                    if (rAuthor !== "" && rContent !== "")
                        return i18n.t("lyric.comments.replyPrefix") + rAuthor + ": " + rContent
                    if (rAuthor !== "")
                        return i18n.t("lyric.comments.replyPrefix") + rAuthor
                    return rContent
                }
            }
        }
    }

    Rectangle {
        x: 66
        anchors.bottom: parent.bottom
        width: Math.max(0, parent.width - 86)
        height: 1
        color: Ui.hairline
    }
}
