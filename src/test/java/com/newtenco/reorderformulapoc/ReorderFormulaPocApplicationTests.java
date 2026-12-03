package com.newtenco.reorderformulapoc;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.function.Executable;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.stream.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.newtenco.reorderformulapoc.ReorderFormulaPocApplication.*;

class ReorderFormulaPocApplicationTests {
    static Amount a(String n) { return Amount.of(n); }
    static BigDecimal b(String n) { return new BigDecimal(n); }
    static LocalDate d(String n) { return LocalDate.parse(n); }
    static Observation o(String date, String n) { return new Observation(d(date),a(n)); }
    static final Set<LocalDate> HOLIDAYS = Set.of(d("2026-05-02"),d("2026-05-05"),d("2026-05-09"));
    static final Source STORE = new Source(Basis.STORE,"검증용 매장 이력",null);
    static final Source MARKET = new Source(Basis.MARKET,"고정 상권 일평균 5팩",a("5"));
    static List<Observation> observations(int count) {
        return IntStream.range(0,count).mapToObj(i -> new Observation(d("2026-04-01").plusDays(i),a("5"))).toList();
    }
    static List<Receipt> receipts(int count) {
        List<Receipt> r = new ArrayList<>(IntStream.range(0,count).mapToObj(i -> new Receipt("입고"+i,"점포A","품목A",true)).toList());
        r.add(new Receipt("미입고","점포A","품목A",false));
        r.add(new Receipt("다른점포","점포B","품목A",true));
        r.add(new Receipt("다른품목","점포A","품목B",true));
        r.add(new Receipt("입고0","점포A","품목A",true));
        return r;
    }
    static Market market(boolean region, boolean revenue, boolean size, String item, String unit) {
        return new Market(region,revenue,size,item,unit,a("8"));
    }
    static void equal(String name, Object expected, Object actual) {
        System.out.println(name+" | 기대값="+expected+" | 실제값="+actual);
        assertEquals(expected,actual,name);
    }
    static void qty(String name, String expected, Amount actual) {
        String[] parts=expected.split("/");
        Amount e=new Amount(b(parts[0]),parts.length==1?BigDecimal.ONE:b(parts[1]));
        System.out.println(name+" | 수기 기대값="+expected+" | 실제값(정확한 분수)="+actual);
        assertNotNull(actual,name);
        assertEquals(0,e.compareTo(actual),name+": 수기 기대값과 실제값 불일치");
    }
    static DynamicTest scenario(String id, String purpose, String inputs, String manual, Executable body) {
        return DynamicTest.dynamicTest(id+" "+purpose, () -> {
            System.out.println("\n"+id+" "+purpose+"\n고정 입력: "+inputs+"\n수기 계산: "+manual);
            try { body.execute(); System.out.println(id+" PASS"); }
            catch(Throwable t) { System.out.println(id+" FAIL | 원인="+t); throw t; }
        });
    }
    static Order order(String current,String pending,String before,String period,String safety,String minimum,String unit,String shelf) {
        return ReorderFormulaPocApplication.order(a(current),a(pending),a(before),a(period),a(safety),b(minimum),b(unit),a(shelf));
    }
    static void orderCheck(Order r,String raw,String available,String rawNeed,String need,String recommended,boolean stockout,boolean waste) {
        qty("입고일 제한 전 가용재고",raw,r.rawAvailable()); qty("입고일 시작 가용재고",available,r.available());
        qty("제한 전 추가 필요량",rawNeed,r.rawNeed()); qty("추가 필요량",need,r.need());
        qty("권장 추가 발주량",recommended,new Amount(r.recommended(),BigDecimal.ONE));
        equal("품절 경고",stockout,r.stockout()); equal("폐기 위험 경고",waste,r.wasteRisk());
    }
    @TestFactory Stream<DynamicTest> 검증사례() {
        return Stream.of(
            scenario("T01","실입고 9회는 상권 사용","실입고 9회, 관측 7일, 상권 8팩/일; 미입고·타점포·타품목·중복 입고ID 포함","9<10 → 상권",() -> {
                Source s=source("점포A","품목A","팩",receipts(9),observations(7),market(true,true,true,"품목A","팩"));
                equal("근거",Basis.MARKET,s.basis()); qty("상권 일평균","8",s.marketDaily());
            }),
            scenario("T02","관측 6일은 상권 사용","실입고 10회, 관측 6일, 비교 가능한 상권 8팩/일","6<7 → 상권",() -> equal("근거",Basis.MARKET,source("점포A","품목A","팩",receipts(10),observations(6),market(true,true,true,"품목A","팩")).basis())),
            scenario("T03","매장 이력 경계값","실입고 10회, 관측 7일","10≥10 및 7≥7 → 매장",() -> equal("근거",Basis.STORE,source("점포A","품목A","팩",receipts(10),observations(7),null).basis())),
            scenario("T04","산출 불가와 상권 비교 조건","실입고 9회, 관측 6일; 상권 없음 또는 지역·매출·규모·품목·단위 중 하나 불일치","모두 산출 불가, 수량은 0이 아닌 없음",() -> {
                List<Market> invalid=Arrays.asList(null,market(false,true,true,"품목A","팩"),market(true,false,true,"품목A","팩"),market(true,true,false,"품목A","팩"),market(true,true,true,"품목B","팩"),market(true,true,true,"품목A","kg"));
                for(Market m:invalid) {
                    Source s=source("점포A","품목A","팩",receipts(9),observations(6),m);
                    equal("근거",Basis.UNAVAILABLE,s.basis()); assertFalse(s.reason().isBlank());
                    equal("기간 수량",null,demand(s,d("2026-05-01"),3,observations(6),HOLIDAYS,defaultSeasons()));
                    System.out.println("산출 불가 이유="+s.reason());
                }
            }),
            scenario("T05","공휴일 우선 분류","2026-05-02 토요일 공휴일, 05-03 일요일, 05-04 월요일","공휴일, 주말, 평일 각각 단일 유형",() -> {
                equal("토요일 공휴일",DayType.HOLIDAY,type(d("2026-05-02"),HOLIDAYS));
                equal("일요일",DayType.WEEKEND,type(d("2026-05-03"),HOLIDAYS)); equal("월요일",DayType.WEEKDAY,type(d("2026-05-04"),HOLIDAYS));
            }),
            scenario("T06","유형·시즌·요일 및 시즌 변경","표본 03-02 월=4,03-09 월=8,03-03 화=90,06-01 월=100; 목표03-16 및06-15","봄 월요일=(4+8)/2=6; 여름을 봄으로 변경시=(4+8+100)/3=112/3",() -> {
                List<Observation> os=List.of(o("2026-03-02","4"),o("2026-03-09","8"),o("2026-03-03","90"),o("2026-06-01","100"));
                Prediction p=predict(d("2026-03-16"),os,HOLIDAYS,defaultSeasons()); equal("일치 일수",2,p.matchedDays()); qty("봄 월요일","6",p.quantity());
                Map<Month,String> seasons=defaultSeasons(); seasons.put(Month.JUNE,"SPRING");
                Prediction changed=predict(d("2026-06-15"),os,HOLIDAYS,seasons); equal("변경 후 일수",3,changed.matchedDays()); qty("변경 후 평균","112/3",changed.quantity());
                equal("겨울 1월", "WINTER",defaultSeasons().get(Month.JANUARY)); equal("가을", "AUTUMN",defaultSeasons().get(Month.NOVEMBER));
            }),
            scenario("T07","표본 1일은 전체 평균","03-02 월=4,03-03 화=10,03-04 수=16; 목표03-09 월","일치 1일; 전체(4+10+16)/3=10",() -> {
                Prediction p=predict(d("2026-03-09"),List.of(o("2026-03-02","4"),o("2026-03-03","10"),o("2026-03-04","16")),HOLIDAYS,defaultSeasons());
                equal("일치 일수",1,p.matchedDays()); equal("전체 평균 대체",true,p.overallFallback()); qty("예상량","10",p.quantity());
            }),
            scenario("T08","공휴일 2일은 요일 무관 평균","05-02 토 공휴일=6,05-05 화 공휴일=10,05-03 일=99; 목표05-09 공휴일","공휴일만 (6+10)/2=8",() -> {
                Prediction p=predict(d("2026-05-09"),List.of(o("2026-05-02","6"),o("2026-05-05","10"),o("2026-05-03","99")),HOLIDAYS,defaultSeasons());
                equal("일치 일수",2,p.matchedDays()); equal("전체 평균 대체",false,p.overallFallback()); qty("예상량","8",p.quantity());
            }),
            scenario("T09","확인된 0과 누락 구분","05-01 마감 0,05-02 누락,05-03 직접 소비 6; 05-04 한국 현재일","관측 2일, 총6, 전체평균3",() -> {
                List<Observation> os=aggregate("점포A","품목A",false,d("2026-05-01"),d("2026-05-01"),d("2026-05-04"),Instant.parse("2026-05-03T15:00:00Z"),Map.of(d("2026-05-01"),true),List.of(m("기록","2026-05-03",Kind.DIRECT_CONSUMPTION,"6",1,true)));
                equal("관측 날짜",List.of(d("2026-05-01"),d("2026-05-03")),os.stream().map(Observation::date).toList()); qty("확인된 0","0",os.getFirst().quantity());
                qty("전체 평균","3",predict(d("2026-05-04"),os,HOLIDAYS,defaultSeasons()).quantity());
            }),
            scenario("T10","집계 범위·정정·마감 해제·품목 소비 유형","참조05-02~08, 등록05-03, 현재 한국05-08; 상세 고정 기록은 출력 참조","최종 직접 소비:05-03=7,05-05=0; 판매형은05-03=50,05-05=0",() -> aggregateChecks()),
            scenario("T11","월평균 템플릿 독립 계산","2024-02 관측10,20; 03 관측3,6,9; 커버4일","2월30/2=15,×29=435;3월18/3=6,×31=186;평균310.5;평균일수30;일10.35;커버41.4",() -> {
                Monthly r=monthly(List.of(o("2024-02-01","10"),o("2024-02-02","20"),o("2024-03-01","3"),o("2024-03-02","6"),o("2024-03-03","9")),List.of(YearMonth.of(2024,2),YearMonth.of(2024,3)),4);
                qty("2월 합계","30",r.months().get(0).observedTotal()); equal("2월 관측수",2,r.months().get(0).observedDays()); qty("2월 일평균","15",r.months().get(0).daily()); qty("2월 환산","435",r.months().get(0).converted());
                qty("3월 합계","18",r.months().get(1).observedTotal()); equal("3월 관측수",3,r.months().get(1).observedDays()); qty("3월 일평균","6",r.months().get(1).daily()); qty("3월 환산","186",r.months().get(1).converted());
                qty("월환산 평균","310.5",r.averageConverted()); qty("평균 일수","30",r.averageDays()); qty("일 기준값","10.35",r.daily()); qty("커버량","41.4",r.covered());
            }),
            scenario("T12","다음 달 전체와 입고일 포함 커버량 구분","현재2026-04-29, 상권5/일, 입고05-02, 커버3일, 소비가능2일","5월31×5=155;05-02~04=15;04-29~05-01=15;유통기간05-02~03=10",() -> {
                qty("다음 달","155",nextMonthDemand(MARKET,d("2026-04-29"),List.of(),HOLIDAYS,defaultSeasons()));
                qty("커버 소모량","15",demand(MARKET,d("2026-05-02"),3,List.of(),HOLIDAYS,defaultSeasons()));
                qty("입고 전 소모량","15",demand(MARKET,d("2026-04-29"),3,List.of(),HOLIDAYS,defaultSeasons()));
                qty("유통기간 소모량","10",demand(MARKET,d("2026-05-02"),2,List.of(),HOLIDAYS,defaultSeasons()));
                List<Observation> os=List.of(o("2026-03-02","2"),o("2026-03-09","4"),o("2026-03-03","10"));
                qty("매장 날짜별 합산(월3+화16/3)","25/3",demand(STORE,d("2026-03-16"),2,os,HOLIDAYS,defaultSeasons()));
            }),
            scenario("T13","미입고 제외","현재20, 미입고100, 입고 전6, 기간20, 안전0, 최소1, 단위1, 유통100","가용14;추가6;권장6",() -> orderCheck(order("20","100","6","20","0","1","1","100"),"14","14","6","6","6",false,false)),
            scenario("T14","안전재고 반영","현재10, 미입고0, 입고 전0, 기간10, 안전3, 최소1, 단위1, 유통100","추가10+3-10=3",() -> orderCheck(order("10","0","0","10","3","1","1","100"),"10","10","3","3","3",false,false)),
            scenario("T15","추가 필요량 0과 음수 제한","기간8, 안전2, 현재10 또는11; 미입고0, 입고 전0, 최소12, 단위12, 유통100","현재10→0;현재11→-1을0으로 제한;최소주문 적용 안함",() -> {
                orderCheck(order("10","0","0","8","2","12","12","100"),"10","10","0","0","0",false,false);
                orderCheck(order("11","0","0","8","2","12","12","100"),"11","11","-1","0","0",false,false);
            }),
            scenario("T16","양수 필요량 최소주문 미만","현재0, 미입고0, 입고 전0, 기간3, 안전0, 최소10, 단위5, 유통100","추가3;MAX(3,10)=10;권장10",() -> orderCheck(order("0","0","0","3","0","10","5","100"),"0","0","3","3","10",false,false)),
            scenario("T17","설계서 사례와 최소주문 비배수","일5, 커버3, 안전2, 가용2, 최소1, 단위12, 유통100; 별도 필요1 최소13 단위12","5×3+2-2=15;ceil(15/12)×12=24;ceil(13/12)×12=24",() -> {
                Amount period=demand(MARKET,d("2026-05-02"),3,List.of(),HOLIDAYS,defaultSeasons()); qty("기간 소모량","15",period);
                Order r=ReorderFormulaPocApplication.order(a("2"),a("0"),a("0"),period,a("2"),b("1"),b("12"),a("100"));
                orderCheck(r,"2","2","15","15","24",false,false);
                orderCheck(order("0","0","0","1","0","13","12","100"),"0","0","1","1","24",false,false);
            }),
            scenario("T18","정확한 발주단위 및 무반올림 경계","현재0, 미입고0, 입고 전0, 안전0, 최소1, 단위12, 유통100; 필요12 및12.000000000000000000000000000000000001","정확히12→12;12보다 극소량 큼→24",() -> {
                orderCheck(order("0","0","0","12","0","1","12","100"),"0","0","12","12","12",false,false);
                Order r=order("0","0","0","12.000000000000000000000000000000000001","0","1","12","100"); qty("극소 초과 권장량","24",new Amount(r.recommended(),BigDecimal.ONE));
                Amount third=a("1").divide(3); qty("무한소수 합산 보존","1",third.add(third).add(third));
            }),
            scenario("T19","입고 전 품절 경고와 0 제한","현재4, 미입고99, 입고 전6, 기간5, 안전1, 최소1, 단위1, 유통100; 별도 현재6 경계","4-6=-2→0,품절;추가6;현재6이면0이나 품절 경고 없음",() -> {
                orderCheck(order("4","99","6","5","1","1","1","100"),"-2","0","6","6","6",true,false);
                orderCheck(order("6","0","6","5","1","1","1","100"),"0","0","6","6","6",false,false);
            }),
            scenario("T20","올림 후 폐기 위험과 경계","현재0, 미입고0, 입고 전0, 기간13, 안전0, 최소1, 단위12, 유통 예상20 또는24","권장24;24>20 경고,24=24 경고없음;수량 유지",() -> {
                orderCheck(order("0","0","0","13","0","1","12","20"),"0","0","13","13","24",false,true);
                orderCheck(order("0","0","0","13","0","1","12","24"),"0","0","13","13","24",false,false);
            })
        );
    }
    static Movement m(String id,String date,Kind kind,String n,int revision,boolean valid) {
        return new Movement(id,"점포A","품목A",d(date),kind,b(n),revision,valid);
    }
    static void aggregateChecks() {
        List<Movement> records=List.of(
            m("참조전","2026-05-01",Kind.DIRECT_CONSUMPTION,"100",1,true),
            m("등록전","2026-05-02",Kind.DIRECT_CONSUMPTION,"100",1,true),
            m("수정","2026-05-03",Kind.DIRECT_CONSUMPTION,"7",2,true),
            m("수정","2026-05-03",Kind.DIRECT_CONSUMPTION,"70",1,true),
            m("취소","2026-05-04",Kind.DIRECT_CONSUMPTION,"9",1,true),
            m("취소","2026-05-04",Kind.DIRECT_CONSUMPTION,"9",2,false),
            m("판매","2026-05-03",Kind.SALE,"50",1,true),
            m("입고","2026-05-03",Kind.RECEIPT,"100",1,true),
            m("조정","2026-05-03",Kind.ADJUSTMENT,"100",1,true),
            m("이동","2026-05-03",Kind.TRANSFER,"100",1,true),
            m("오늘","2026-05-08",Kind.DIRECT_CONSUMPTION,"100",1,true),
            new Movement("타점포","점포B","품목A",d("2026-05-03"),Kind.DIRECT_CONSUMPTION,b("100"),1,true),
            new Movement("타품목","점포A","품목B",d("2026-05-03"),Kind.DIRECT_CONSUMPTION,b("100"),1,true));
        Map<LocalDate,Boolean> closures=Map.of(d("2026-05-04"),false,d("2026-05-05"),true,d("2026-05-06"),false);
        System.out.println("고정 원본 기록="+records+"; 최종 마감 상태="+closures+"; 기준시각=2026-05-07T15:00Z");
        for(boolean sale:List.of(false,true)) {
            List<Observation> os=aggregate("점포A","품목A",sale,d("2026-05-03"),d("2026-05-02"),d("2026-05-08"),Instant.parse("2026-05-07T15:00:00Z"),closures,records);
            equal("판매차감="+sale+" 관측 날짜",List.of(d("2026-05-03"),d("2026-05-05")),os.stream().map(Observation::date).toList());
            qty("최종 원본일 소모량",sale?"50":"7",os.getFirst().quantity()); qty("마감 0","0",os.getLast().quantity());
        }
    }
}
