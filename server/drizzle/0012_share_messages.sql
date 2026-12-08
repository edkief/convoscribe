CREATE TABLE "share_messages" (
	"id" serial PRIMARY KEY NOT NULL,
	"share_id" text NOT NULL,
	"viewer" text NOT NULL,
	"role" text NOT NULL,
	"content" text NOT NULL,
	"covered_ms" bigint,
	"total_ms" bigint,
	"created_at" timestamp with time zone DEFAULT now() NOT NULL
);
--> statement-breakpoint
ALTER TABLE "share_messages" ADD CONSTRAINT "share_messages_share_id_shares_id_fk" FOREIGN KEY ("share_id") REFERENCES "public"."shares"("id") ON DELETE cascade ON UPDATE no action;--> statement-breakpoint
CREATE INDEX "share_messages_share_viewer" ON "share_messages" USING btree ("share_id","viewer","id");