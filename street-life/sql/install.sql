CREATE TABLE IF NOT EXISTS street_life_loot (
  id INT UNSIGNED NOT NULL AUTO_INCREMENT,
  thief_id INT UNSIGNED NOT NULL,
  thief VARCHAR(35) NOT NULL,
  victim_id INT UNSIGNED NOT NULL,
  item_id INT UNSIGNED NOT NULL,
  enchant INT NOT NULL,
  amount INT NOT NULL,
  PRIMARY KEY (id)
);
CREATE TABLE IF NOT EXISTS street_life_held (
  object_id INT NOT NULL,
  owner_id INT UNSIGNED NOT NULL,
  PRIMARY KEY (object_id)
);
CREATE TABLE IF NOT EXISTS street_life_past (
  bot_id INT UNSIGNED NOT NULL,
  player_id INT UNSIGNED NOT NULL,
  what VARCHAR(20) NOT NULL,
  thing VARCHAR(80) NOT NULL,
  at BIGINT NOT NULL,
  PRIMARY KEY (bot_id, player_id, what)
);
