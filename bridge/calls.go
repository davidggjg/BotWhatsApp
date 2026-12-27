package bridge

import (
	"context"
	"encoding/json"
	"time"

	"go.mau.fi/whatsmeow/types"
)

// callJSON describes an incoming call for the app.
func callJSON(meta types.BasicCallMeta, media string, group bool) string {
	payload := map[string]interface{}{
		"id":        meta.CallID,
		"from":      meta.From.String(),
		"fromUser":  meta.From.User,
		"creator":   meta.CallCreator.String(),
		"media":     media,
		"isGroup":   group || !meta.GroupJID.IsEmpty(),
		"groupJid":  meta.GroupJID.String(),
		"timestamp": meta.Timestamp.Unix(),
	}
	if payload["timestamp"].(int64) <= 0 {
		payload["timestamp"] = time.Now().Unix()
	}
	out, err := json.Marshal(payload)
	if err != nil {
		return "{}"
	}
	return string(out)
}

// RejectCall declines an incoming call. from is the JID the call came from and
// callID the id given in the call event.
//
// WhatsApp has no "block all calls" switch for a linked device, so declining
// each call as it arrives is the only way to do it. The caller sees the same
// thing as a decline from the phone.
func RejectCall(from string, callID string) error {
	cli, err := requireClient()
	if err != nil {
		return err
	}
	jid, err := types.ParseJID(from)
	if err != nil {
		return err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	return cli.RejectCall(ctx, jid, callID)
}

// SetAvailability tells WhatsApp whether this device is online.
//
// Staying offline keeps the bot from marking the user as online in everyone's
// chat list the moment it starts, and stops read receipts from going out for
// messages it only looked at. WhatsApp only delivers presence updates from
// other people while we are available, so this is a trade and the app decides.
func SetAvailability(online bool) error {
	cli, err := requireClient()
	if err != nil {
		return err
	}
	state := types.PresenceUnavailable
	if online {
		state = types.PresenceAvailable
	}
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	return cli.SendPresence(ctx, state)
}
