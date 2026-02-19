# Tank Location Validator

Compares delivery tank GPS coordinates between Salesforce and ADDS systems.  
Flags records where coordinates differ by more than **300 meters** for delivery routing reprocessing.

## Flow

```
delivery_routing DB → get divisions
        ↓
  for each division:
        ↓
    ┌─ SF page loop (offset + limit) ─────────────────────────────┐
    │                                                              │
    │  GET SF /delivery-tanks?division={div}&offset=N&limit=200   │
    │         ↓                                                    │
    │  extract unique account numbers from this page               │
    │         ↓                                                    │
    │  GET ADDS /locations?accountNumbers=...  (for this page)     │
    │         ↓                                                    │
    │  compare SF coords vs ADDS coords                            │
    │  distance > 300m?  →  add compositeID to reprocess list      │
    │         ↓                                                    │
    │  more pages? → next offset                                   │
    └──────────────────────────────────────────────────────────────┘
        ↓
  output: CSV reports + reprocess IDs
```

## Project Structure

```
src/main/groovy/com/paracogas/validator/
├── Application.groovy           # Entry point
├── AppConfig.groovy             # Configuration loader
├── DatabaseService.groovy       # Queries divisions from MySQL
├── DistanceService.groovy       # Haversine / OSRM distance calculation
├── HttpClientService.groovy     # Calls SF and ADDS Mule endpoints
├── TankLocationValidator.groovy # Core comparison logic
├── Models.groovy                # Data classes (SfDeliveryTank, AddsDeliveryLocation, etc.)
├── GeoUtils.groovy              # Haversine formula
└── ReportWriter.groovy          # CSV and console report output
```

## Setup

### Prerequisites
- Java 17+
- IntelliJ IDEA (Community or Ultimate)
- MySQL `delivery_routing` database accessible
- SF and ADDS Mule endpoints running

### Configuration

Edit `src/main/resources/application.properties`:

```properties
db.url=jdbc:mysql://localhost:3306/delivery_routing
db.user=your_user
db.password=your_password

sf.endpoint.url=http://localhost:8081/api/v1/delivery-tanks
adds.endpoint.url=http://localhost:8082/api/v1/adds/locations

validation.distance.threshold.meters=300
sf.page.size=200
output.file=./output/validation-results.csv

# Distance calculation method: HAVERSINE or OSRM
distance.method=HAVERSINE

# OSRM settings (only used when distance.method=OSRM)
osrm.url=http://localhost:5000
osrm.profile=car
osrm.fallback.to.haversine=true
```

### Distance Calculation Methods

| Method | Description | Pros | Cons |
|--------|-------------|------|------|
| `HAVERSINE` | Straight-line (great-circle) distance | Fast, no dependencies | Doesn't account for roads |
| `OSRM` | Driving distance via self-hosted OSRM | Real road distance, more accurate for delivery routing | Requires running OSRM instance, slower |

When using **OSRM**, the app calls `GET /route/v1/{profile}/{lon1},{lat1};{lon2},{lat2}?overview=false` on your self-hosted instance. If OSRM is unreachable and `osrm.fallback.to.haversine=true`, it will fall back to Haversine for that particular calculation (logged as `HAVERSINE_FALLBACK` in the output).

### ADDS Null Coordinates

ADDS now returns `latitude` and `longitude` fields, but some records have `null` values. These are flagged as `ADDS_MISSING_COORDINATES` in the output and added to the reprocess list.

You can also place an `application.properties` file in the project root to override classpath defaults.

### IntelliJ Setup

1. **Open** → Select the project root folder (contains `build.gradle`)
2. IntelliJ will auto-detect Gradle and import
3. Wait for Gradle sync to complete
4. **Run** → `Application.main()` or use `./gradlew run`

## Running

```bash
# Via Gradle
./gradlew run

# Or build a fat JAR and run
./gradlew build
java -jar build/libs/tank-location-validator-1.0.0.jar
```

## Output

After execution, the `output/` directory will contain:

| File | Description |
|------|-------------|
| `validation-results.csv` | All records with comparison details |
| `validation-results-mismatches.csv` | Only mismatched records |
| `validation-results-reprocess-ids.txt` | Plain list of composite IDs to reprocess |
| `validation.log` | Full execution log |

## Database Query

The divisions query defaults to:

```sql
SELECT DISTINCT division_code FROM divisions WHERE active = 1 ORDER BY division_code
```

Update `DatabaseService.groovy` to match your actual schema.
