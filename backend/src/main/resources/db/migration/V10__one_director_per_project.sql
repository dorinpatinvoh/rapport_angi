-- A country may now have one director per project, and each director manages one project.
-- Directors holding both projects keep their access (director_project stays NULL) until the
-- super administrator chooses their project: the right project cannot be inferred here.

-- The column is rebuilt because H2 attaches the foreign key to ux_director_country, which
-- makes a plain DROP INDEX fail there. This form behaves the same on H2 and PostgreSQL.
ALTER TABLE users ADD COLUMN director_country_new VARCHAR(2) REFERENCES sales_countries(code);
UPDATE users SET director_country_new = director_country;
ALTER TABLE users DROP COLUMN director_country;
ALTER TABLE users RENAME COLUMN director_country_new TO director_country;

ALTER TABLE users ADD COLUMN director_project VARCHAR(20);
UPDATE users SET director_project = (SELECT MIN(dp.project_code) FROM director_projects dp WHERE dp.user_id = users.id)
WHERE director_country IS NOT NULL AND (SELECT COUNT(*) FROM director_projects dp WHERE dp.user_id = users.id) = 1;
CREATE UNIQUE INDEX ux_director_country_project ON users(director_country, director_project);
