-- MySQL dump 10.13  Distrib 8.0.32, for Win64 (x86_64)
--
-- Host: localhost    Database: secondhand
-- ------------------------------------------------------
-- Server version	8.0.32

/*!40101 SET @OLD_CHARACTER_SET_CLIENT=@@CHARACTER_SET_CLIENT */;
/*!40101 SET @OLD_CHARACTER_SET_RESULTS=@@CHARACTER_SET_RESULTS */;
/*!40101 SET @OLD_COLLATION_CONNECTION=@@COLLATION_CONNECTION */;
/*!50503 SET NAMES utf8mb4 */;
/*!40103 SET @OLD_TIME_ZONE=@@TIME_ZONE */;
/*!40103 SET TIME_ZONE='+00:00' */;
/*!40014 SET @OLD_UNIQUE_CHECKS=@@UNIQUE_CHECKS, UNIQUE_CHECKS=0 */;
/*!40014 SET @OLD_FOREIGN_KEY_CHECKS=@@FOREIGN_KEY_CHECKS, FOREIGN_KEY_CHECKS=0 */;
/*!40101 SET @OLD_SQL_MODE=@@SQL_MODE, SQL_MODE='NO_AUTO_VALUE_ON_ZERO' */;
/*!40111 SET @OLD_SQL_NOTES=@@SQL_NOTES, SQL_NOTES=0 */;

--
-- Table structure for table `barters`
--

DROP TABLE IF EXISTS `barters`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `barters` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) DEFAULT NULL,
  `goods_id` bigint DEFAULT NULL,
  `goods_title` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `offer_desc` varchar(300) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `offer_title` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `owner_id` bigint DEFAULT NULL,
  `requester_id` bigint DEFAULT NULL,
  `requester_name` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `responded_at` datetime(6) DEFAULT NULL,
  `status` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_barters_owner` (`owner_id`),
  KEY `idx_barters_requester` (`requester_id`)
) ENGINE=InnoDB AUTO_INCREMENT=2 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `barters`
--

LOCK TABLES `barters` WRITE;
/*!40000 ALTER TABLE `barters` DISABLE KEYS */;
INSERT INTO `barters` VALUES (1,'2026-10-13 13:06:30.336640',5,'Apple Watch Series 9','带保护套，想看电子书换着用','九成新 Kindle Paperwhite',2,3,'买家小明','2026-10-13 13:06:30.441906','已同意');
/*!40000 ALTER TABLE `barters` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `group_buys`
--

DROP TABLE IF EXISTS `group_buys`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `group_buys` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `building` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `closed_at` datetime(6) DEFAULT NULL,
  `created_at` datetime(6) DEFAULT NULL,
  `goods_id` bigint DEFAULT NULL,
  `goods_title` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `initiator_id` bigint DEFAULT NULL,
  `initiator_name` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `status` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `target_count` int DEFAULT NULL,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB AUTO_INCREMENT=6 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `group_buys`
--

LOCK TABLES `group_buys` WRITE;
/*!40000 ALTER TABLE `group_buys` DISABLE KEYS */;
INSERT INTO `group_buys` VALUES (1,'12 栋','2026-10-13 13:06:30.169350','2026-10-13 13:06:30.010561',4,'iPad Air 5',3,'买家小明','已成团',3),(3,'12 栋',NULL,'2026-10-13 13:11:33.319682',5,'Apple Watch Series 9',2,'测试用户','拼单中',3),(4,'2 栋',NULL,'2026-10-13 16:46:37.374507',10,'线性代数（第六版）',2,'测试用户','拼单中',2),(5,'2 栋',NULL,'2026-10-13 16:46:53.821816',10,'线性代数（第六版）',2,'测试用户','拼单中',3);
/*!40000 ALTER TABLE `group_buys` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `group_buy_members`
--

DROP TABLE IF EXISTS `group_buy_members`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `group_buy_members` (
  `group_buy_id` bigint NOT NULL,
  `user_id` bigint DEFAULT NULL,
  KEY `FK273b53pfxhv028e8pgddsj0u5` (`group_buy_id`),
  CONSTRAINT `FK273b53pfxhv028e8pgddsj0u5` FOREIGN KEY (`group_buy_id`) REFERENCES `group_buys` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `group_buy_members`
--

LOCK TABLES `group_buy_members` WRITE;
/*!40000 ALTER TABLE `group_buy_members` DISABLE KEYS */;
INSERT INTO `group_buy_members` VALUES (1,3),(1,2),(1,1),(3,2),(3,1),(4,2),(5,2);
/*!40000 ALTER TABLE `group_buy_members` ENABLE KEYS */;
UNLOCK TABLES;
/*!40103 SET TIME_ZONE=@OLD_TIME_ZONE */;

/*!40101 SET SQL_MODE=@OLD_SQL_MODE */;
/*!40014 SET FOREIGN_KEY_CHECKS=@OLD_FOREIGN_KEY_CHECKS */;
/*!40014 SET UNIQUE_CHECKS=@OLD_UNIQUE_CHECKS */;
/*!40101 SET CHARACTER_SET_CLIENT=@OLD_CHARACTER_SET_CLIENT */;
/*!40101 SET CHARACTER_SET_RESULTS=@OLD_CHARACTER_SET_RESULTS */;
/*!40101 SET COLLATION_CONNECTION=@OLD_COLLATION_CONNECTION */;
/*!40111 SET SQL_NOTES=@OLD_SQL_NOTES */;

-- Dump completed on 2026-12-24  7:36:33
