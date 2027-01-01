// Runs once, when the database volume is empty.
// Creates the user for the report server, with access to the "reports" database only.
db.getSiblingDB("reports").createUser({
  user: "report",
  pwd: process.env.REPORT_DB_PASSWORD,
  roles: [{ role: "readWrite", db: "reports" }],
});
