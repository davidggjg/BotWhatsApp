// Package bridge exposes a gomobile-friendly WhatsApp client built on whatsmeow.
//
// Everything crossing the Go <-> Kotlin boundary uses only gomobile-supported
// types: string, int, bool, []byte, error and interfaces. Rich payloads are
// passed as JSON strings.
package bridge

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"go.mau.fi/whatsmeow"
	"go.mau.fi/whatsmeow/proto/waE2E"
	"go.mau.fi/whatsmeow/store/sqlstore"
	"go.mau.fi/whatsmeow/types"
	"go.mau.fi/whatsmeow/types/events"
	waLog "go.mau.fi/whatsmeow/util/log"

	_ "modernc.org/sqlite" // pure-Go SQLite driver, works on android/arm64
)

// EventHandler is implemented on the Kotlin side. All callbacks are invoked
// from Go goroutines, so the implementation must be thread-safe and must not
// block for long.
type EventHandler interface {
	// OnQR delivers a raw QR payload to render. Empty string means the QR
	// phase ended.
	OnQR(code string, timeoutSeconds int)
	// OnPairCode delivers a phone-number pairing code (alternative to QR).
	OnPairCode(code string)
	// OnStatus delivers a connection state change: "connecting", "connected",
	// "disconnected", "logged_out", "pair_success", "error".
	OnStatus(state string, detail string)
	// OnMessage delivers an incoming (or own-device) message as JSON.
	OnMessage(messageJSON string)
	// OnReceipt delivers delivery/read receipts as JSON. May be ignored.
	OnReceipt(receiptJSON string)
	// OnCall delivers an incoming call as JSON. The app decides whether to
	// reject it; the bridge never does so on its own.
	OnCall(callJSON string)
	// OnLog delivers library log lines. level is debug/info/warn/error.
	OnLog(level string, message string)
}

type bridgeState struct {
	mu        sync.Mutex
	client    *whatsmeow.Client
	container *sqlstore.Container
	db        *sql.DB
	handler   EventHandler
	dataDir   string
	cancelQR  context.CancelFunc
	running   bool
	lastQR    string

	lastForcedReconnect time.Time
}

var st = &bridgeState{}

// ---------------------------------------------------------------------------
// Lifecycle
// ---------------------------------------------------------------------------

// Start opens the session store in dataDir and connects. If the device is not
// yet linked, OnQR is called repeatedly with fresh codes until the user scans
// one. Safe to call again after Stop.
func Start(dataDir string, handler EventHandler) error {
	st.mu.Lock()
	defer st.mu.Unlock()
	if st.running {
		return errors.New("bridge already running")
	}
	if handler == nil {
		return errors.New("handler is nil")
	}
	if err := os.MkdirAll(dataDir, 0o700); err != nil {
		return fmt.Errorf("create data dir: %w", err)
	}
	st.handler = handler
	st.dataDir = dataDir

	logger := newLogger(handler)
	ctx := context.Background()

	dbPath := filepath.Join(dataDir, "session.db")
	dsn := "file:" + dbPath + "?_pragma=foreign_keys(1)&_pragma=busy_timeout(10000)&_pragma=journal_mode(WAL)"
	db, err := sql.Open("sqlite", dsn)
	if err != nil {
		return fmt.Errorf("open session db: %w", err)
	}
	db.SetMaxOpenConns(1) // modernc sqlite + WAL: keep it simple and safe
	if err := db.PingContext(ctx); err != nil {
		db.Close()
		return fmt.Errorf("ping session db: %w", err)
	}
	if err := initAuxTables(ctx, db); err != nil {
		db.Close()
		return fmt.Errorf("init aux tables: %w", err)
	}

	// Driver is modernc's "sqlite"; whatsmeow's dialect name is "sqlite3".
	container := sqlstore.NewWithDB(db, "sqlite3", logger)
	if err := container.Upgrade(ctx); err != nil {
		db.Close()
		return fmt.Errorf("upgrade store: %w", err)
	}

	device, err := container.GetFirstDevice(ctx)
	if err != nil {
		db.Close()
		return fmt.Errorf("get device: %w", err)
	}

	// WhatsApp closes a websocket that has been quiet for roughly 40 seconds
	// with a 428. whatsmeow's own default picks a random 20-30s interval and
	// then waits 10s for the reply, which lands right on that edge and is why
	// keepalives were timing out about once a minute. Ping sooner.
	whatsmeow.KeepAliveIntervalMin = 15 * time.Second
	whatsmeow.KeepAliveIntervalMax = 25 * time.Second

	client := whatsmeow.NewClient(device, logger)
	client.EnableAutoReconnect = true
	client.InitialAutoReconnect = true
	client.AutoTrustIdentity = true
	client.ErrorOnSubscribePresenceWithoutToken = false

	st.db = db
	st.container = container
	st.client = client
	st.running = true

	client.AddEventHandler(func(evt interface{}) { st.dispatch(evt) })

	if client.Store.ID == nil {
		qrCtx, cancel := context.WithCancel(ctx)
		st.cancelQR = cancel
		qrChan, err := client.GetQRChannel(qrCtx)
		if err != nil {
			cancel()
			st.teardownLocked()
			return fmt.Errorf("qr channel: %w", err)
		}
		go st.pumpQR(qrChan)
	}

	handler.OnStatus("connecting", "")
	if err := client.Connect(); err != nil {
		st.teardownLocked()
		return fmt.Errorf("connect: %w", err)
	}
	return nil
}

// Stop disconnects but keeps the session on disk, so Start pairs again without
// a new QR scan.
func Stop() {
	st.mu.Lock()
	defer st.mu.Unlock()
	if !st.running {
		return
	}
	if st.client != nil {
		st.client.Disconnect()
	}
	st.teardownLocked()
}

func (s *bridgeState) teardownLocked() {
	if s.cancelQR != nil {
		s.cancelQR()
		s.cancelQR = nil
	}
	if s.db != nil {
		s.db.Close()
		s.db = nil
	}
	s.client = nil
	s.container = nil
	s.running = false
	s.lastQR = ""
}

// Logout unlinks this device from the WhatsApp account and wipes the session.
// The next Start will require a fresh QR scan.
func Logout() error {
	cli, err := requireClient()
	if err != nil {
		return err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	if err := cli.Logout(ctx); err != nil {
		return err
	}
	Stop()
	return nil
}

// IsConnected reports whether the websocket is currently up.
func IsConnected() bool {
	cli, err := requireClient()
	if err != nil {
		return false
	}
	return cli.IsConnected()
}

// IsLoggedIn reports whether a linked session exists and is authenticated.
func IsLoggedIn() bool {
	cli, err := requireClient()
	if err != nil {
		return false
	}
	return cli.IsLoggedIn()
}

// OwnJID returns the linked account's JID, or empty if not linked.
func OwnJID() string {
	cli, err := requireClient()
	if err != nil || cli.Store.ID == nil {
		return ""
	}
	return cli.Store.ID.String()
}

// SelfChatJID returns the JID of the user's own "Message yourself" chat, or
// empty if not linked. Unlike OwnJID it has no device suffix, so it can be
// used as a destination.
func SelfChatJID() string {
	cli, err := requireClient()
	if err != nil || cli.Store.ID == nil {
		return ""
	}
	return cli.Store.ID.ToNonAD().String()
}

// LastQR returns the most recent QR payload, for UI that attaches late.
func LastQR() string {
	st.mu.Lock()
	defer st.mu.Unlock()
	return st.lastQR
}

// PairWithPhoneNumber requests a pairing code for the given number in full
// international format without '+' (e.g. 972501234567). Use instead of QR.
func PairWithPhoneNumber(phone string, displayName string) (string, error) {
	cli, err := requireClient()
	if err != nil {
		return "", err
	}
	if cli.Store.ID != nil {
		return "", errors.New("already linked")
	}
	if displayName == "" {
		displayName = "BotWhatsApp"
	}
	ctx, cancel := context.WithTimeout(context.Background(), 60*time.Second)
	defer cancel()
	code, err := cli.PairPhone(ctx, phone, true, whatsmeow.PairClientChrome, displayName)
	if err != nil {
		return "", err
	}
	st.mu.Lock()
	h := st.handler
	st.mu.Unlock()
	if h != nil {
		h.OnPairCode(code)
	}
	return code, nil
}

func requireClient() (*whatsmeow.Client, error) {
	st.mu.Lock()
	defer st.mu.Unlock()
	if !st.running || st.client == nil {
		return nil, errors.New("bridge not running")
	}
	return st.client, nil
}

// ---------------------------------------------------------------------------
// QR pump
// ---------------------------------------------------------------------------

func (s *bridgeState) pumpQR(ch <-chan whatsmeow.QRChannelItem) {
	for item := range ch {
		s.mu.Lock()
		h := s.handler
		s.mu.Unlock()
		if h == nil {
			return
		}
		switch item.Event {
		case "code":
			s.mu.Lock()
			s.lastQR = item.Code
			s.mu.Unlock()
			h.OnQR(item.Code, int(item.Timeout/time.Second))
		case "success":
			s.mu.Lock()
			s.lastQR = ""
			s.mu.Unlock()
			h.OnQR("", 0)
			h.OnStatus("pair_success", "")
		case "timeout":
			h.OnQR("", 0)
			h.OnStatus("error", "qr timeout, restart pairing")
		case "error":
			msg := "unknown"
			if item.Error != nil {
				msg = item.Error.Error()
			}
			h.OnStatus("error", "pairing: "+msg)
		default:
			h.OnStatus("error", "pairing event: "+item.Event)
		}
	}
}

// ---------------------------------------------------------------------------
// Event dispatch
// ---------------------------------------------------------------------------

func (s *bridgeState) dispatch(evt interface{}) {
	s.mu.Lock()
	h := s.handler
	s.mu.Unlock()
	if h == nil {
		return
	}
	switch v := evt.(type) {
	case *events.Connected:
		h.OnStatus("connected", OwnJID())
	case *events.PairSuccess:
		h.OnStatus("pair_success", v.ID.String())
	case *events.Disconnected:
		h.OnStatus("disconnected", "socket closed")
	case *events.StreamReplaced:
		h.OnStatus("error", "stream replaced: another client took over this session")
	case *events.LoggedOut:
		h.OnStatus("logged_out", v.Reason.String())
	case *events.ConnectFailure:
		h.OnStatus("error", fmt.Sprintf("connect failure: %s %s", v.Reason.String(), v.Message))
	case *events.KeepAliveTimeout:
		// whatsmeow only forces a reconnect after 3 minutes of failures, which
		// is slow on a phone that changes networks. Nudge it sooner — but not
		// so eagerly that a doze-throttled socket turns into a reconnect storm,
		// which would look far worse to WhatsApp than a quiet connection.
		h.OnStatus("degraded", fmt.Sprintf("keepalive failed %d time(s)", v.ErrorCount))
		if v.ErrorCount >= 3 && time.Since(v.LastSuccess) > 90*time.Second {
			s.mu.Lock()
			cli := s.client
			recent := time.Since(s.lastForcedReconnect) < 2*time.Minute
			if !recent {
				s.lastForcedReconnect = time.Now()
			}
			s.mu.Unlock()
			if cli != nil && !recent {
				h.OnLog("warn", "forcing reconnect after repeated keepalive failures")
				go cli.ResetConnection()
			}
		}
	case *events.KeepAliveRestored:
		h.OnStatus("connected", "keepalive restored")
	case *events.ClientOutdated:
		h.OnStatus("error", "client outdated: the bridge needs a whatsmeow update")
	case *events.TemporaryBan:
		h.OnStatus("error", fmt.Sprintf("temporary ban: %s (expires in %s)", v.Code.String(), v.Expire))
	case *events.CallOffer:
		h.OnCall(callJSON(v.BasicCallMeta, "audio", false))
	case *events.CallOfferNotice:
		h.OnCall(callJSON(v.BasicCallMeta, v.Media, v.Type == "group"))
	case *events.Message:
		s.handleMessage(h, v)
	case *events.Receipt:
		if b, err := json.Marshal(map[string]any{
			"chat":      v.Chat.String(),
			"sender":    v.Sender.String(),
			"type":      string(v.Type),
			"ids":       v.MessageIDs,
			"timestamp": v.Timestamp.Unix(),
		}); err == nil {
			h.OnReceipt(string(b))
		}
	}
}

func (s *bridgeState) handleMessage(h EventHandler, evt *events.Message) {
	if evt.Message == nil {
		return
	}
	// Cache the protobuf so media can be downloaded later, even after restart.
	s.cacheMessage(evt)

	m := buildMessageJSON(evt)
	b, err := json.Marshal(m)
	if err != nil {
		h.OnLog("error", "marshal message: "+err.Error())
		return
	}
	h.OnMessage(string(b))
}

func buildMessageJSON(evt *events.Message) map[string]any {
	msg := unwrap(evt.Message)
	text, caption := extractText(msg)
	mediaType, mimeType, fileName, fileLength, seconds, isVoice := describeMedia(msg)
	quotedID, quotedText, quotedSender, quotedMediaType := extractQuoted(msg)
	revokedID := extractRevoke(evt)

	return map[string]any{
		"isRevoke":        revokedID != "",
		"revokedId":       revokedID,
		"id":              evt.Info.ID,
		"chat":            evt.Info.Chat.String(),
		"chatUser":        evt.Info.Chat.User,
		"sender":          evt.Info.Sender.String(),
		"senderUser":      evt.Info.Sender.User,
		"fromMe":          evt.Info.IsFromMe,
		"isGroup":         evt.Info.IsGroup,
		"isSelfChat":      isSelfChat(evt),
		"isStatus":        evt.Info.Chat.Server == types.BroadcastServer && evt.Info.Chat.User == "status",
		"pushName":        evt.Info.PushName,
		"timestamp":       evt.Info.Timestamp.Unix(),
		"type":            evt.Info.Type,
		"text":            text,
		"caption":         caption,
		"mediaType":       mediaType,
		"mimeType":        mimeType,
		"fileName":        fileName,
		"fileLength":      fileLength,
		"seconds":         seconds,
		"isVoiceNote":     isVoice,
		"quotedId":        quotedID,
		"quotedText":      quotedText,
		"quotedSender":    quotedSender,
		"quotedMediaType": quotedMediaType,
		"urls":            extractURLs(text + " " + caption + " " + quotedText),
	}
}

// isSelfChat reports whether the message is in the user's "Message yourself"
// chat, which is the primary control channel for the bot.
func isSelfChat(evt *events.Message) bool {
	st.mu.Lock()
	cli := st.client
	st.mu.Unlock()
	if cli == nil || cli.Store.ID == nil {
		return false
	}
	own := cli.Store.ID.ToNonAD()
	if evt.Info.Chat.ToNonAD() == own {
		return true
	}
	// LID addressing: compare the alternative address too.
	if !cli.Store.LID.IsEmpty() && evt.Info.Chat.ToNonAD() == cli.Store.LID.ToNonAD() {
		return true
	}
	return false
}

// unwrap digs through ephemeral / view-once / device-sent wrappers.
func unwrap(msg *waE2E.Message) *waE2E.Message {
	for i := 0; i < 5 && msg != nil; i++ {
		switch {
		case msg.GetEphemeralMessage().GetMessage() != nil:
			msg = msg.GetEphemeralMessage().GetMessage()
		case msg.GetViewOnceMessage().GetMessage() != nil:
			msg = msg.GetViewOnceMessage().GetMessage()
		case msg.GetViewOnceMessageV2().GetMessage() != nil:
			msg = msg.GetViewOnceMessageV2().GetMessage()
		case msg.GetViewOnceMessageV2Extension().GetMessage() != nil:
			msg = msg.GetViewOnceMessageV2Extension().GetMessage()
		case msg.GetDocumentWithCaptionMessage().GetMessage() != nil:
			msg = msg.GetDocumentWithCaptionMessage().GetMessage()
		case msg.GetDeviceSentMessage().GetMessage() != nil:
			msg = msg.GetDeviceSentMessage().GetMessage()
		default:
			return msg
		}
	}
	return msg
}

// extractRevoke returns the ID of the message this one deletes, if it is a
// deletion at all. WhatsApp sends a deletion as an ordinary message carrying a
// protocol message of type REVOKE, which names the message being removed.
func extractRevoke(evt *events.Message) string {
	pm := evt.Message.GetProtocolMessage()
	if pm == nil {
		if inner := evt.Message.GetDeviceSentMessage().GetMessage(); inner != nil {
			pm = inner.GetProtocolMessage()
		}
	}
	if pm == nil || pm.GetType() != waE2E.ProtocolMessage_REVOKE {
		return ""
	}
	return pm.GetKey().GetID()
}

func extractText(msg *waE2E.Message) (text string, caption string) {
	if msg == nil {
		return "", ""
	}
	if c := msg.GetConversation(); c != "" {
		text = c
	} else if e := msg.GetExtendedTextMessage(); e != nil {
		text = e.GetText()
	}
	switch {
	case msg.GetImageMessage() != nil:
		caption = msg.GetImageMessage().GetCaption()
	case msg.GetVideoMessage() != nil:
		caption = msg.GetVideoMessage().GetCaption()
	case msg.GetDocumentMessage() != nil:
		caption = msg.GetDocumentMessage().GetCaption()
	}
	return text, caption
}

func describeMedia(msg *waE2E.Message) (mediaType, mimeType, fileName string, fileLength int64, seconds int, isVoice bool) {
	if msg == nil {
		return
	}
	switch {
	case msg.GetImageMessage() != nil:
		m := msg.GetImageMessage()
		return "image", m.GetMimetype(), "", int64(m.GetFileLength()), 0, false
	case msg.GetVideoMessage() != nil:
		m := msg.GetVideoMessage()
		return "video", m.GetMimetype(), "", int64(m.GetFileLength()), int(m.GetSeconds()), false
	case msg.GetAudioMessage() != nil:
		m := msg.GetAudioMessage()
		return "audio", m.GetMimetype(), "", int64(m.GetFileLength()), int(m.GetSeconds()), m.GetPTT()
	case msg.GetDocumentMessage() != nil:
		m := msg.GetDocumentMessage()
		return "document", m.GetMimetype(), m.GetFileName(), int64(m.GetFileLength()), 0, false
	case msg.GetStickerMessage() != nil:
		m := msg.GetStickerMessage()
		return "sticker", m.GetMimetype(), "", int64(m.GetFileLength()), 0, false
	}
	return "", "", "", 0, 0, false
}

// contextInfoOf returns the ContextInfo of whichever message type carries one.
func contextInfoOf(msg *waE2E.Message) *waE2E.ContextInfo {
	if msg == nil {
		return nil
	}
	switch {
	case msg.GetExtendedTextMessage() != nil:
		return msg.GetExtendedTextMessage().GetContextInfo()
	case msg.GetImageMessage() != nil:
		return msg.GetImageMessage().GetContextInfo()
	case msg.GetVideoMessage() != nil:
		return msg.GetVideoMessage().GetContextInfo()
	case msg.GetAudioMessage() != nil:
		return msg.GetAudioMessage().GetContextInfo()
	case msg.GetDocumentMessage() != nil:
		return msg.GetDocumentMessage().GetContextInfo()
	case msg.GetStickerMessage() != nil:
		return msg.GetStickerMessage().GetContextInfo()
	}
	return nil
}

func extractQuoted(msg *waE2E.Message) (id, text, sender, mediaType string) {
	ci := contextInfoOf(msg)
	if ci == nil || ci.GetStanzaID() == "" {
		return
	}
	id = ci.GetStanzaID()
	sender = ci.GetParticipant()
	if q := ci.GetQuotedMessage(); q != nil {
		inner := unwrap(q)
		t, c := extractText(inner)
		text = strings.TrimSpace(t + " " + c)
		mediaType, _, _, _, _, _ = describeMedia(inner)
	}
	return
}

func extractURLs(s string) []string {
	var out []string
	for _, f := range strings.Fields(s) {
		if strings.HasPrefix(f, "http://") || strings.HasPrefix(f, "https://") {
			out = append(out, strings.Trim(f, ".,;)\"'"))
		}
	}
	if out == nil {
		out = []string{}
	}
	return out
}

// ---------------------------------------------------------------------------
// Logger
// ---------------------------------------------------------------------------

type kotlinLogger struct {
	h      EventHandler
	prefix string
}

func newLogger(h EventHandler) waLog.Logger { return &kotlinLogger{h: h} }

func (l *kotlinLogger) emit(level, msg string, args ...interface{}) {
	if l.h == nil {
		return
	}
	text := msg
	if len(args) > 0 {
		text = fmt.Sprintf(msg, args...)
	}
	if l.prefix != "" {
		text = "[" + l.prefix + "] " + text
	}
	l.h.OnLog(level, text)
}

func (l *kotlinLogger) Warnf(msg string, args ...interface{})  { l.emit("warn", msg, args...) }
func (l *kotlinLogger) Errorf(msg string, args ...interface{}) { l.emit("error", msg, args...) }
func (l *kotlinLogger) Infof(msg string, args ...interface{})  { l.emit("info", msg, args...) }
func (l *kotlinLogger) Debugf(msg string, args ...interface{}) { l.emit("debug", msg, args...) }
func (l *kotlinLogger) Sub(module string) waLog.Logger {
	p := module
	if l.prefix != "" {
		p = l.prefix + "/" + module
	}
	return &kotlinLogger{h: l.h, prefix: p}
}
