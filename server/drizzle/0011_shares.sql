CREATE TABLE "share_views" (
	"share_id" text NOT NULL,
	"viewer" text NOT NULL,
	"first_opened_at" timestamp with time zone DEFAULT now() NOT NULL,
	"last_opened_at" timestamp with time zone DEFAULT now() NOT NULL,
	CONSTRAINT "share_views_share_id_viewer_pk" PRIMARY KEY("share_id","viewer")
);
--> statement-breakpoint
CREATE TABLE "shares" (
	"id" text PRIMARY KEY NOT NULL,
	"token" text NOT NULL,
	"owner" text NOT NULL,
	"sync_id" text NOT NULL,
	"include_audio" boolean NOT NULL,
	"allow_questions" boolean NOT NULL,
	"created_at" timestamp with time zone DEFAULT now() NOT NULL,
	CONSTRAINT "shares_token_unique" UNIQUE("token")
);
--> statement-breakpoint
ALTER TABLE "share_views" ADD CONSTRAINT "share_views_share_id_shares_id_fk" FOREIGN KEY ("share_id") REFERENCES "public"."shares"("id") ON DELETE cascade ON UPDATE no action;--> statement-breakpoint
CREATE INDEX "share_views_viewer" ON "share_views" USING btree ("viewer");--> statement-breakpoint
CREATE INDEX "shares_owner_sync_id" ON "shares" USING btree ("owner","sync_id");