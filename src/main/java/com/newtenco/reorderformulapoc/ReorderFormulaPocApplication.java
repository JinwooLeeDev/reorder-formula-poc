package com.newtenco.reorderformulapoc;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.util.*;

/** 독립 수식 검증 PoC. 날짜별 방식과 월평균 방식의 선택 정책은 미정이다. */
public final class ReorderFormulaPocApplication {
    private ReorderFormulaPocApplication() {}

    // BigDecimal 수량의 정확한 분수로 순환소수 평균도 중간 반올림 없이 계산한다.
    public record Amount(BigDecimal numerator, BigDecimal denominator) {
        public static Amount of(String n) { return new Amount(new BigDecimal(n), BigDecimal.ONE); }
        public Amount add(Amount b) { return new Amount(numerator.multiply(b.denominator).add(b.numerator.multiply(denominator)), denominator.multiply(b.denominator)); }
        public Amount subtract(Amount b) { return add(new Amount(b.numerator.negate(), b.denominator)); }
        public Amount multiply(int n) { return new Amount(numerator.multiply(BigDecimal.valueOf(n)), denominator); }
        public Amount divide(int n) { return new Amount(numerator, denominator.multiply(BigDecimal.valueOf(n))); }
        public int compareTo(Amount b) { return numerator.multiply(b.denominator).compareTo(b.numerator.multiply(denominator)); }
        public Amount max(Amount b) { return compareTo(b) >= 0 ? this : b; }
        public BigDecimal ceilUnits(BigDecimal unit) { return numerator.divide(denominator.multiply(unit), 0, RoundingMode.CEILING).multiply(unit); }
        public String toString() { return numerator.stripTrailingZeros().toPlainString() + "/" + denominator.stripTrailingZeros().toPlainString(); }
    }
    public static final Amount ZERO = Amount.of("0");
    public enum Kind { SALE, DIRECT_CONSUMPTION, RECEIPT, ADJUSTMENT, TRANSFER }
    public enum DayType { HOLIDAY, WEEKEND, WEEKDAY }
    public enum Basis { STORE, MARKET, UNAVAILABLE }
    public record Movement(String id, String store, String item, LocalDate originalDate, Kind kind,
                           BigDecimal quantity, int revision, boolean valid) {}
    public record Receipt(String id, String store, String item, boolean received) {}
    public record Observation(LocalDate date, Amount quantity) {}
    public record Market(boolean comparableRegion, boolean comparableRevenue, boolean comparableSize,
                         String item, String unit, Amount daily) {}
    public record Source(Basis basis, String reason, Amount marketDaily) {}

    // 마감 입력은 해당 점포·품목의 최종 상태이다. 기록 ID별 가장 높은 정정 차수를 적용한다.
    public static List<Observation> aggregate(String store, String item, boolean saleDeducted,
            LocalDate registered, LocalDate referenceStart, LocalDate referenceEnd, Instant now,
            Map<LocalDate, Boolean> closures, List<Movement> movements) {
        LocalDate yesterday = now.atZone(ZoneId.of("Asia/Seoul")).toLocalDate().minusDays(1);
        LocalDate start = registered.isAfter(referenceStart) ? registered : referenceStart;
        LocalDate end = referenceEnd.isBefore(yesterday) ? referenceEnd : yesterday;
        Map<String, Movement> latest = new HashMap<>();
        for (Movement m : movements) {
            if (m.store.equals(store) && m.item.equals(item))
                latest.merge(m.id, m, (a,b) -> a.revision > b.revision ? a : b);
        }
        List<Observation> result = new ArrayList<>();
        for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
            Amount sum = ZERO;
            boolean recorded = false;
            for (Movement m : latest.values()) {
                if (m.valid && m.originalDate.equals(d) && m.kind == (saleDeducted ? Kind.SALE : Kind.DIRECT_CONSUMPTION)) {
                    sum = sum.add(new Amount(m.quantity, BigDecimal.ONE)); recorded = true;
                }
            }
            if (recorded || Boolean.TRUE.equals(closures.get(d))) result.add(new Observation(d, sum));
        }
        return result;
    }
    public static Source source(String store, String item, String unit, List<Receipt> receipts,
                                List<Observation> observations, Market market) {
        long count = receipts.stream().filter(r -> r.received && r.store.equals(store) && r.item.equals(item)).map(Receipt::id).distinct().count();
        if (count >= 10 && observations.size() >= 7) return new Source(Basis.STORE, "실입고 10회 및 관측 7일 조건 충족", null);
        if (market != null && market.comparableRegion && market.comparableRevenue && market.comparableSize
                && market.item.equals(item) && market.unit.equals(unit) && market.daily != null)
            return new Source(Basis.MARKET, "매장 이력 부족: 비교 가능한 고정 상권 입력 사용", market.daily);
        return new Source(Basis.UNAVAILABLE, "매장 이력 부족 및 비교 가능한 상권 참고량 없음", null);
    }
    public static DayType type(LocalDate date, Set<LocalDate> holidays) {
        if (holidays.contains(date)) return DayType.HOLIDAY;
        return date.getDayOfWeek().getValue() >= 6 ? DayType.WEEKEND : DayType.WEEKDAY;
    }
    public static Map<Month, String> defaultSeasons() {
        Map<Month,String> result = new EnumMap<>(Month.class);
        for (Month m : Month.values()) result.put(m, switch(m.getValue()) {
            case 3,4,5 -> "SPRING"; case 6,7,8 -> "SUMMER"; case 9,10,11 -> "AUTUMN"; default -> "WINTER";
        });
        return result;
    }
    public record Prediction(Amount quantity, int matchedDays, boolean overallFallback) {}
    public static Prediction predict(LocalDate target, List<Observation> observations, Set<LocalDate> holidays, Map<Month,String> seasons) {
        DayType t = type(target, holidays);
        List<Observation> matched = observations.stream().filter(o -> type(o.date, holidays) == t
                && Objects.equals(seasons.get(o.date.getMonth()), seasons.get(target.getMonth()))
                && (t == DayType.HOLIDAY || o.date.getDayOfWeek() == target.getDayOfWeek())).toList();
        List<Observation> chosen = matched.size() >= 2 ? matched : observations;
        return new Prediction(chosen.stream().map(Observation::quantity).reduce(ZERO, Amount::add).divide(chosen.size()), matched.size(), matched.size() < 2);
    }
    // 산출 불가 상태의 수요량은 null이다. 호출자는 이를 0으로 변환하지 않는다.
    public static Amount demand(Source source, LocalDate start, int days, List<Observation> observations, Set<LocalDate> holidays, Map<Month,String> seasons) {
        if (source.basis == Basis.UNAVAILABLE) return null;
        Amount total = ZERO;
        for (int i=0; i<days; i++) total = total.add(source.basis == Basis.MARKET ? source.marketDaily : predict(start.plusDays(i), observations, holidays, seasons).quantity);
        return total;
    }
    public static Amount nextMonthDemand(Source source, LocalDate today, List<Observation> observations, Set<LocalDate> holidays, Map<Month,String> seasons) {
        YearMonth month = YearMonth.from(today).plusMonths(1);
        return demand(source, month.atDay(1), month.lengthOfMonth(), observations, holidays, seasons);
    }
    public record MonthValue(YearMonth month, Amount observedTotal, int observedDays, Amount daily, Amount converted) {}
    public record Monthly(List<MonthValue> months, Amount averageConverted, Amount averageDays, Amount daily, Amount covered) {}
    // 검증용 대상 월은 관측이 있는 월만 입력한다. 빈 월 처리 정책은 확인이 필요하다.
    public static Monthly monthly(List<Observation> observations, List<YearMonth> months, int coverDays) {
        List<MonthValue> rows = new ArrayList<>();
        Amount converted = ZERO; int calendarDays = 0;
        for (YearMonth month : months) {
            List<Observation> selected = observations.stream().filter(o -> YearMonth.from(o.date).equals(month)).toList();
            Amount sum = selected.stream().map(Observation::quantity).reduce(ZERO, Amount::add);
            Amount daily = sum.divide(selected.size());
            Amount full = daily.multiply(month.lengthOfMonth());
            rows.add(new MonthValue(month,sum,selected.size(),daily,full));
            converted = converted.add(full); calendarDays += month.lengthOfMonth();
        }
        Amount baseline = converted.divide(calendarDays);
        return new Monthly(List.copyOf(rows),converted.divide(months.size()), Amount.of(""+calendarDays).divide(months.size()),baseline,baseline.multiply(coverDays));
    }
    public record Order(Amount beforeArrival, Amount rawAvailable, Amount available, boolean stockout,
                        Amount periodDemand, Amount safety, Amount rawNeed, Amount need,
                        BigDecimal recommended, Amount shelfDemand, boolean wasteRisk) {}
    // PoC 가정: 오늘부터 입고 전날까지 차감하며 입고일과 소비 가능 기간 시작일을 포함한다.
    // 미입고 발주는 계산에서 제외한다. 음수 시작 재고를 0으로 제한하는 것은 검증용 가정이다.
    // 폐기 경고는 신규 권장량만 비교한다. 기존 재고 유통기한 및 선입선출 정책은 확인이 필요하다.
    public static Order order(Amount current, Amount pending, Amount beforeArrival, Amount period,
                              Amount safety, BigDecimal minimum, BigDecimal unit, Amount shelfDemand) {
        Amount raw = current.subtract(beforeArrival), available = raw.max(ZERO);
        Amount rawNeed = period.add(safety).subtract(available), need = rawNeed.max(ZERO);
        BigDecimal recommended = need.compareTo(ZERO) == 0 ? BigDecimal.ZERO : need.max(new Amount(minimum,BigDecimal.ONE)).ceilUnits(unit);
        return new Order(beforeArrival,raw,available,raw.compareTo(ZERO)<0,period,safety,rawNeed,need,recommended,shelfDemand,
                new Amount(recommended,BigDecimal.ONE).compareTo(shelfDemand)>0);
    }
}
