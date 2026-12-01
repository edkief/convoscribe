CREATE TABLE "llm_jobs" (
	"id" text PRIMARY KEY NOT NULL,
	"owner" text NOT NULL,
	"status" text NOT NULL,
	"text" text DEFAULT '' NOT NULL,
	"error" text,
	"created_at" timestamp with time zone DEFAULT now() NOT NULL,
	"updated_at" timestamp with time zone DEFAULT now() NOT NULL,
	"finished_at" timestamp with time zone
);
--> statement-breakpoint
CREATE INDEX "llm_jobs_owner_status" ON "llm_jobs" USING btree ("owner","status");--> statement-breakpoint
CREATE INDEX "llm_jobs_finished_at" ON "llm_jobs" USING btree ("finished_at");