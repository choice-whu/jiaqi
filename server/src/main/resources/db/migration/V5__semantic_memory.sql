CREATE TABLE jq_preference_embedding (
 owner_id varchar(64) NOT NULL, tag varchar(40) NOT NULL,
 model_version varchar(80) NOT NULL, vector_data text NOT NULL,
 PRIMARY KEY(owner_id,tag),
 FOREIGN KEY(owner_id,tag) REFERENCES jq_preference(owner_id,tag) ON DELETE CASCADE
);
