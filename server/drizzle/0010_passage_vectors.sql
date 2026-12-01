CREATE TABLE "passage_index_state" (
	"owner" text NOT NULL,
	"sync_id" text NOT NULL,
	"model_id" text NOT NULL,
	"manifest_hash" text NOT NULL,
	"text_hash" text NOT NULL,
	"source" text NOT NULL,
	"indexed_at" timestamp with time zone DEFAULT now() NOT NULL,
	CONSTRAINT "passage_index_state_owner_sync_id_pk" PRIMARY KEY("owner","sync_id")
);
--> statement-breakpoint
CREATE TABLE "passage_vectors" (
	"owner" text NOT NULL,
	"sync_id" text NOT NULL,
	"position" integer NOT NULL,
	"first_line" integer NOT NULL,
	"last_line" integer NOT NULL,
	"model_id" text NOT NULL,
	"vector" "bytea" NOT NULL,
	CONSTRAINT "passage_vectors_owner_sync_id_position_pk" PRIMARY KEY("owner","sync_id","position")
);
--> statement-breakpoint
ALTER TABLE "ask_across_messages" ADD COLUMN "unindexed" integer;--> statement-breakpoint
CREATE INDEX "passage_vectors_owner_model" ON "passage_vectors" USING btree ("owner","model_id");