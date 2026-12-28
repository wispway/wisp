package store

import (
	"context"
	"errors"
	"fmt"
	"testing"
	"time"

	"github.com/wispway/wisp/server/internal/model"
)

func TestDeferredRegistrationAndEmailIdentity(t *testing.T) {
	ctx := context.Background()
	st := NewMemory()
	u := model.User{ID: "one", Email: "one@example.org", Username: "alias@example.org"}
	if _, err := st.RegisterUser(ctx, RegisterUserParams{User: u, DeferSession: true, Now: time.Now()}); err != nil {
		t.Fatal(err)
	}
	if len(st.devices) != 0 || len(st.refreshTokens) != 0 {
		t.Fatal("registration created a phantom session")
	}
	if _, err := st.FindUserByEmail(ctx, u.Username); !errors.Is(err, ErrNotFound) {
		t.Fatal("display username matched an email lookup")
	}
	if got, err := st.FindUserByEmail(ctx, u.Email); err != nil || got.ID != u.ID {
		t.Fatal("missing email identity")
	}
}

func TestAnnouncementFeedLimitDoesNotHideAdminEntries(t *testing.T) {
	ctx := context.Background()
	st := NewMemory()
	for i := 0; i < 102; i++ {
		if _, err := st.UpsertAnnouncement(ctx, model.Announcement{ID: fmt.Sprintf("ann_%03d", i), Active: i != 101}, nil); err != nil {
			t.Fatal(err)
		}
	}
	public, err := st.ListAnnouncements(ctx, true)
	if err != nil || len(public) != 100 || public[0].ID != "ann_100" {
		t.Fatal("expected latest 100 active items")
	}
	all, err := st.ListAnnouncements(ctx, false)
	if err != nil || len(all) != 102 || all[101].ID != "ann_000" {
		t.Fatal("old items missing from admin list")
	}
}
