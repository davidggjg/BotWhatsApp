package bridge

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"time"

	"go.mau.fi/whatsmeow"
	"go.mau.fi/whatsmeow/proto/waE2E"
	"go.mau.fi/whatsmeow/types"
	"go.mau.fi/whatsmeow/types/events"
	"google.golang.org/protobuf/proto"
)

const sendTimeout = 120 * time.Second

// SendText sends a plain text message. If replyToID is non-empty the message is
// sent as a reply, quoting that message (replyToSender may be empty for DMs).
func SendText(chatJID string, text string, replyToID string, replyToSender string) (string, error) {
	cli, err := requireClient()
	if err != nil {
		return "", err
	}
	to, err := types.ParseJID(chatJID)
	if err != nil {
		return "", fmt.Errorf("bad chat jid %q: %w", chatJID, err)
	}
	msg := &waE2E.Message{}
	if replyToID != "" {
		msg.ExtendedTextMessage = &waE2E.ExtendedTextMessage{
			Text:        proto.String(text),
			ContextInfo: buildContext(replyToID, replyToSender, to),
		}
	} else {
		msg.Conversation = proto.String(text)
	}
	ctx, cancel := context.WithTimeout(context.Background(), sendTimeout)
	defer cancel()
	resp, err := cli.SendMessage(ctx, to, msg)
	if err != nil {
		return "", err
	}
	return resp.ID, nil
}

// SendFile uploads a local file and sends it. kind must be one of
// "image", "video", "audio", "voice", "document" or "auto".
// SendFile uploads a file and sends it. seconds is the playing time of audio
// or video; WhatsApp shows 0:00 and may refuse to play a voice note without it.
func SendFile(chatJID string, path string, kind string, caption string, mimeType string, seconds int, replyToID string, replyToSender string) (string, error) {
	cli, err := requireClient()
	if err != nil {
		return "", err
	}
	to, err := types.ParseJID(chatJID)
	if err != nil {
		return "", fmt.Errorf("bad chat jid %q: %w", chatJID, err)
	}
	data, err := os.ReadFile(path)
	if err != nil {
		return "", fmt.Errorf("read %s: %w", path, err)
	}
	if len(data) == 0 {
		return "", errors.New("file is empty")
	}
	if mimeType == "" {
		mimeType = guessMime(path)
	}
	if kind == "" || kind == "auto" {
		kind = kindFromMime(mimeType)
	}

	mediaType := uploadTypeFor(kind)
	ctx, cancel := context.WithTimeout(context.Background(), sendTimeout)
	defer cancel()
	up, err := cli.Upload(ctx, data, mediaType)
	if err != nil {
		return "", fmt.Errorf("upload: %w", err)
	}

	ctxInfo := buildContext(replyToID, replyToSender, to)
	msg := &waE2E.Message{}
	switch kind {
	case "image":
		msg.ImageMessage = &waE2E.ImageMessage{
			Caption:       proto.String(caption),
			Mimetype:      proto.String(mimeType),
			URL:           proto.String(up.URL),
			DirectPath:    proto.String(up.DirectPath),
			MediaKey:      up.MediaKey,
			FileEncSHA256: up.FileEncSHA256,
			FileSHA256:    up.FileSHA256,
			FileLength:    proto.Uint64(up.FileLength),
			ContextInfo:   ctxInfo,
		}
	case "video":
		msg.VideoMessage = &waE2E.VideoMessage{
			Caption:       proto.String(caption),
			Mimetype:      proto.String(mimeType),
			Seconds:       proto.Uint32(uint32(max(seconds, 0))),
			URL:           proto.String(up.URL),
			DirectPath:    proto.String(up.DirectPath),
			MediaKey:      up.MediaKey,
			FileEncSHA256: up.FileEncSHA256,
			FileSHA256:    up.FileSHA256,
			FileLength:    proto.Uint64(up.FileLength),
			ContextInfo:   ctxInfo,
		}
	case "sticker":
		// A sticker is an image as far as the upload is concerned; it is the
		// message type that makes WhatsApp render it without a bubble.
		msg.StickerMessage = &waE2E.StickerMessage{
			Mimetype: proto.String(mimeType),
			// WhatsApp lays a sticker out from these rather than from the
			// file, and some clients show a blank square without them. The
			// app always produces 512x512, which is the only size WhatsApp
			// renders.
			Height:        proto.Uint32(512),
			Width:         proto.Uint32(512),
			IsAnimated:    proto.Bool(false),
			URL:           proto.String(up.URL),
			DirectPath:    proto.String(up.DirectPath),
			MediaKey:      up.MediaKey,
			FileEncSHA256: up.FileEncSHA256,
			FileSHA256:    up.FileSHA256,
			FileLength:    proto.Uint64(up.FileLength),
			ContextInfo:   ctxInfo,
		}
	case "audio", "voice":
		msg.AudioMessage = &waE2E.AudioMessage{
			Mimetype:      proto.String(mimeType),
			Seconds:       proto.Uint32(uint32(max(seconds, 0))),
			URL:           proto.String(up.URL),
			DirectPath:    proto.String(up.DirectPath),
			MediaKey:      up.MediaKey,
			FileEncSHA256: up.FileEncSHA256,
			FileSHA256:    up.FileSHA256,
			FileLength:    proto.Uint64(up.FileLength),
			PTT:           proto.Bool(kind == "voice"),
			ContextInfo:   ctxInfo,
		}
	default:
		msg.DocumentMessage = &waE2E.DocumentMessage{
			Caption:       proto.String(caption),
			Mimetype:      proto.String(mimeType),
			FileName:      proto.String(filepath.Base(path)),
			URL:           proto.String(up.URL),
			DirectPath:    proto.String(up.DirectPath),
			MediaKey:      up.MediaKey,
			FileEncSHA256: up.FileEncSHA256,
			FileSHA256:    up.FileSHA256,
			FileLength:    proto.Uint64(up.FileLength),
			ContextInfo:   ctxInfo,
		}
	}

	resp, err := cli.SendMessage(ctx, to, msg)
	if err != nil {
		return "", err
	}
	return resp.ID, nil
}

// React sends an emoji reaction to a message. Pass an empty emoji to remove.
func React(chatJID string, messageID string, senderJID string, emoji string) error {
	cli, err := requireClient()
	if err != nil {
		return err
	}
	to, err := types.ParseJID(chatJID)
	if err != nil {
		return err
	}
	sender := to
	if senderJID != "" {
		if s, err := types.ParseJID(senderJID); err == nil {
			sender = s
		}
	}
	ctx, cancel := context.WithTimeout(context.Background(), sendTimeout)
	defer cancel()
	_, err = cli.SendMessage(ctx, to, cli.BuildReaction(to, sender, messageID, emoji))
	return err
}

// MarkRead marks a single message as read.
func MarkRead(chatJID string, messageID string, senderJID string) error {
	cli, err := requireClient()
	if err != nil {
		return err
	}
	chat, err := types.ParseJID(chatJID)
	if err != nil {
		return err
	}
	sender := chat
	if senderJID != "" {
		if s, err := types.ParseJID(senderJID); err == nil {
			sender = s
		}
	}
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	return cli.MarkRead(ctx, []types.MessageID{messageID}, time.Now(), chat, sender)
}

// SetPresence publishes typing/recording state: "composing", "recording" or "paused".
func SetPresence(chatJID string, state string) error {
	cli, err := requireClient()
	if err != nil {
		return err
	}
	chat, err := types.ParseJID(chatJID)
	if err != nil {
		return err
	}
	var p types.ChatPresence
	var media types.ChatPresenceMedia
	switch state {
	case "composing":
		p, media = types.ChatPresenceComposing, types.ChatPresenceMediaText
	case "recording":
		p, media = types.ChatPresenceComposing, types.ChatPresenceMediaAudio
	default:
		p, media = types.ChatPresencePaused, types.ChatPresenceMediaText
	}
	return cli.SendChatPresence(context.Background(), chat, p, media)
}

func buildContext(replyToID, replyToSender string, chat types.JID) *waE2E.ContextInfo {
	if replyToID == "" {
		return nil
	}
	participant := replyToSender
	if participant == "" {
		participant = chat.ToNonAD().String()
	}
	ci := &waE2E.ContextInfo{
		StanzaID:    proto.String(replyToID),
		Participant: proto.String(participant),
	}
	if cached := loadCachedProto(replyToID); cached != nil {
		ci.QuotedMessage = cached
	}
	return ci
}

func uploadTypeFor(kind string) whatsmeow.MediaType {
	switch kind {
	case "image", "sticker":
		return whatsmeow.MediaImage
	case "video":
		return whatsmeow.MediaVideo
	case "audio", "voice":
		return whatsmeow.MediaAudio
	default:
		return whatsmeow.MediaDocument
	}
}

func kindFromMime(mime string) string {
	switch {
	case strings.HasPrefix(mime, "image/"):
		return "image"
	case strings.HasPrefix(mime, "video/"):
		return "video"
	case strings.HasPrefix(mime, "audio/"):
		return "audio"
	default:
		return "document"
	}
}

func guessMime(path string) string {
	switch strings.ToLower(filepath.Ext(path)) {
	case ".jpg", ".jpeg":
		return "image/jpeg"
	case ".png":
		return "image/png"
	case ".webp":
		return "image/webp"
	case ".gif":
		return "image/gif"
	case ".mp4":
		return "video/mp4"
	case ".mkv":
		return "video/x-matroska"
	case ".webm":
		return "video/webm"
	case ".mp3":
		return "audio/mpeg"
	case ".m4a":
		return "audio/mp4"
	case ".ogg", ".opus":
		return "audio/ogg; codecs=opus"
	case ".wav":
		return "audio/wav"
	case ".pdf":
		return "application/pdf"
	case ".txt":
		return "text/plain"
	case ".zip":
		return "application/zip"
	default:
		return "application/octet-stream"
	}
}

// ---------------------------------------------------------------------------
// Media cache + download
// ---------------------------------------------------------------------------

func initAuxTables(ctx context.Context, db *sql.DB) error {
	_, err := db.ExecContext(ctx, `
		CREATE TABLE IF NOT EXISTS bot_message_cache (
			msg_id    TEXT PRIMARY KEY,
			chat_jid  TEXT NOT NULL,
			sender    TEXT NOT NULL,
			proto     BLOB NOT NULL,
			created   INTEGER NOT NULL
		);
		CREATE INDEX IF NOT EXISTS idx_bot_message_cache_created
			ON bot_message_cache(created);
	`)
	return err
}

var cacheWrites atomic.Uint64

func (s *bridgeState) cacheMessage(evt *events.Message) {
	s.mu.Lock()
	db := s.db
	s.mu.Unlock()
	if db == nil {
		return
	}
	// Only media messages need caching: the cache exists so media can be
	// downloaded later. Storing every text message as well meant a database
	// write per message, which is pure overhead during a history sync.
	msg := unwrap(evt.Message)
	now := time.Now().Unix()
	chat := evt.Info.Chat.String()
	wrote := false

	if mediaType, _, _, _, _, _ := describeMedia(msg); mediaType != "" {
		if raw, err := proto.Marshal(msg); err == nil {
			_, _ = db.Exec(
				`INSERT OR REPLACE INTO bot_message_cache (msg_id, chat_jid, sender, proto, created)
				 VALUES (?, ?, ?, ?, ?)`,
				evt.Info.ID, chat, evt.Info.Sender.String(), raw, now,
			)
			wrote = true
		}
	}

	// A reply carries a full copy of the message it quotes, media keys and
	// all. Caching that copy is what lets the user transcribe or forward a
	// voice note the bot never saw — one from before it was installed, or
	// from while it was offline. OR IGNORE, so a message we received
	// ourselves is never replaced by the quoted copy.
	if ci := contextInfoOf(msg); ci != nil && ci.GetStanzaID() != "" {
		if q := ci.GetQuotedMessage(); q != nil {
			inner := unwrap(q)
			if mediaType, _, _, _, _, _ := describeMedia(inner); mediaType != "" {
				if raw, err := proto.Marshal(inner); err == nil {
					_, _ = db.Exec(
						`INSERT OR IGNORE INTO bot_message_cache (msg_id, chat_jid, sender, proto, created)
						 VALUES (?, ?, ?, ?, ?)`,
						ci.GetStanzaID(), chat, ci.GetParticipant(), raw, now,
					)
					wrote = true
				}
			}
		}
	}

	if !wrote {
		return
	}
	// Prune every 200th write instead of on every message.
	if cacheWrites.Add(1)%200 == 0 {
		_, _ = db.Exec(`DELETE FROM bot_message_cache WHERE created < ?`, now-14*24*3600)
	}
}

func loadCachedProto(msgID string) *waE2E.Message {
	st.mu.Lock()
	db := st.db
	st.mu.Unlock()
	if db == nil || msgID == "" {
		return nil
	}
	var raw []byte
	if err := db.QueryRow(`SELECT proto FROM bot_message_cache WHERE msg_id = ?`, msgID).Scan(&raw); err != nil {
		return nil
	}
	var m waE2E.Message
	if err := proto.Unmarshal(raw, &m); err != nil {
		return nil
	}
	return &m
}

// DownloadMedia decrypts and writes the media of a previously received message
// to destPath. Returns the path written.
func DownloadMedia(messageID string, destPath string) (string, error) {
	cli, err := requireClient()
	if err != nil {
		return "", err
	}
	msg := loadCachedProto(messageID)
	if msg == nil {
		return "", fmt.Errorf("message %s not in cache", messageID)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Minute)
	defer cancel()
	data, err := cli.DownloadAny(ctx, msg)
	if err != nil {
		return "", fmt.Errorf("download: %w", err)
	}
	if err := os.MkdirAll(filepath.Dir(destPath), 0o700); err != nil {
		return "", err
	}
	if err := os.WriteFile(destPath, data, 0o600); err != nil {
		return "", err
	}
	return destPath, nil
}

// MediaInfo returns JSON describing the cached message's media, or an error if
// the message has none.
func MediaInfo(messageID string) (string, error) {
	msg := loadCachedProto(messageID)
	if msg == nil {
		return "", fmt.Errorf("message %s not in cache", messageID)
	}
	mediaType, mimeType, fileName, fileLength, seconds, isVoice := describeMedia(msg)
	if mediaType == "" {
		return "", errors.New("message has no media")
	}
	return fmt.Sprintf(
		`{"mediaType":%q,"mimeType":%q,"fileName":%q,"fileLength":%d,"seconds":%d,"isVoiceNote":%t}`,
		mediaType, mimeType, fileName, fileLength, seconds, isVoice,
	), nil
}
