CREATE TABLE "ask_across_messages" (
	"id" serial PRIMARY KEY NOT NULL,
	"owner" text NOT NULL,
	"role" text NOT NULL,
	"content" text NOT NULL,
	"filters" jsonb,
	"citations" jsonb,
	"excerpt_count" integer,
	"session_count" integer,
	"semantic" boolean DEFAULT false NOT NULL,
	"job_id" text,
	"created_at" timestamp with time zone DEFAULT now() NOT NULL
);
--> statement-breakpoint
CREATE INDEX "ask_across_messages_owner" ON "ask_across_messages" USING btree ("owner","id");