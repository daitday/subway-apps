package com.daitday.subwayalarm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 제목 + 본문 줄들로 된 도움말/문서 한 덩어리 */
private data class DocSection(val title: String, val lines: List<String>)

@Composable
private fun DocScreen(title: String, intro: String?, sections: List<DocSection>, onBack: () -> Unit, expandable: Boolean, onIntroClick: (() -> Unit)? = null) {
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로") }
            Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
            if (intro != null) item {
                Text(
                    intro, fontSize = 15.sp, color = AppColors.TextSecondary,
                    modifier = Modifier
                        .then(if (onIntroClick != null) Modifier.clickable(onClick = onIntroClick) else Modifier)
                        .padding(vertical = 4.dp),
                )
            }
            items(sections) { sec ->
                var open by remember { mutableStateOf(!expandable) }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(AppColors.Card, RoundedCornerShape(18.dp))
                        .clickable(enabled = expandable) { open = !open }
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(sec.title, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        if (expandable) Text(if (open) "▲" else "▼", color = AppColors.TextSecondary)
                    }
                    if (open) sec.lines.forEach { Text(it, fontSize = 15.sp, lineHeight = 22.sp) }
                }
            }
            item { Text(" ", modifier = Modifier.padding(bottom = 24.dp)) }
        }
    }
}

// ============================ 도움말 ============================

@Composable
fun HelpScreen(onBack: () -> Unit) {
    DocScreen(
        title = "도움말",
        intro = "약속에 늦지 않도록 ① 경로를 만들고 ② 나갈 시각을 알려주고 ③ 이동 중에는 내릴 곳을 알려주는 앱이에요. 항목을 누르면 펼쳐져요.",
        expandable = true,
        onBack = onBack,
        sections = listOf(
            DocSection("🚀 3단계로 시작하기", listOf(
                "1. '내 경로'에서 [+ 걷기] [+ 버스] [+ 지하철]로 집에서 목적지까지 구간을 순서대로 추가해요.",
                "2. 메인 화면 [⏰ 알람] → [+ 알람 추가]에서 약속 시각을 정하면 '⏰ 일어날 시각 · 🏠 나갈 시각'이 계산돼요. [저장]을 누르면 알람이 맞춰져요.",
                "3. 알람이 울리면 일어나고, '지금 나가세요' 알람을 누르면 바로 추적이 시작돼요. 일어날 때, 준비 단계마다, 나갈 때 알려주고, '지금 나가세요'를 누르면 바로 추적이 시작돼요.",
            )),
            DocSection("🗺 경로 만들기", listOf(
                "• 구간은 개수 제한 없이 원하는 순서로 넣을 수 있어요. 예) 걷기 → 버스 → 지하철 → 걷기",
                "• 구간을 누르면 수정, ↑↓로 순서 변경, ✕로 삭제해요.",
                "• 구간을 바꾸면 '✏️ 경로를 바꿨어요' 바가 나오고 시간표는 미리보기로 보여요. [✓ 적용하고 저장]을 누르면 확정되어 첫 탑승·집 나설 시각·기상 시각·알람이 이 경로로 다시 계산되고 저장돼요. 처음 만든 경로는 이름을 물어보고, 불러온 저장 경로는 그대로 덮어 저장해요. [되돌리기]는 바꾸기 전으로.",
                "• 편집 중이 아닐 때 저장 안 된 경로는 카드 아래 [💾 이 경로 저장] 버튼으로 저장해요.",
                "• 저장한 경로를 불러와서 고치고 적용하면 그 저장 경로에도 함께 저장되고, 그 경로를 쓰는 알람도 바뀌어요.",
                "• 지하철은 탈 역과 내릴 역만 고르면 환승 경로는 자동으로 찾아요.",
                "• 탈 것 사이에 걷기를 넣지 않으면 환승 걷기 시간을 거리로 자동 추정해요.",
                "• 위쪽 [경로 검색]은 지하철 구간을 바로 바꾸고, [최근 검색]은 예전에 찾은 지하철 구간을 불러와요.",
                "• ⇅ 버튼은 경로를 통째로 뒤집고 '역순 경로를 저장할까요?'라고 물어요. 이름을 넣고 [저장]하면 새 경로로 저장되고 내 경로도 그 경로로 바뀌어요. [뒤집기만]은 저장 없이 뒤집기만(적용 전).",
                "• 버스는 같은 노선의 반대 방향(길 건너편) 정류장을 찾아 바꿔 줘요(버스 인증키 필요). 못 찾으면 그 버스만 빼니 다시 추가하세요.",
                "• 저장 목록의 [✏️ 경로 편집]을 누르면 그 경로를 내 경로로 불러와 '편집 중'으로 표시해요. 구간을 고치고 [✓ 적용하고 저장] → '덮어쓰기'로 그 경로에 저장돼요.",
                "• 저장 목록의 [↩ 역순], 경로 저장 창의 '돌아오는 길(역순)도 저장'도 이름을 받아 반대 경로를 따로 저장해요. 약속 시각은 불러와서 정하면 돼요.",
                "• 경로를 고치고 [✓ 적용하고 저장]을 누르면 이름을 물어봐요. 불러온 저장 경로를 고친 거라면 '새 경로로 따로 저장'과 '덮어쓰기' 중 고를 수 있어요. ⇅로 뒤집은 경로는 기본이 '새 경로로'라 원래 경로가 지워지지 않아요.",
            )),
            DocSection("🚌 버스 구간", listOf(
                "• 처음 한 번 설정에서 공공데이터포털 인증키를 넣어야 해요. (아래 '인증키 받기' 참고)",
                "• 버스 번호 검색 → 노선 선택 → 🟢 탈 정류장 → 🔴 내릴 정류장 → [적용]",
                "• 정류장마다 '○○ 방면'이 보여요. 같은 이름의 정류장이 도로 양쪽에 있으니 가는 방향을 확인하세요.",
                "• 🚇 표시는 앞뒤 지하철역 근처 정류장이에요.",
                "• 탈 정류장보다 위쪽을 고르면 '종점 지나서' 가는 경로로 처리돼요.",
            )),
            DocSection("⏰ 시간 계획", listOf(
                "• 나가는 시각 기준: 지금(또는 정한 시각) 나가면 몇 시에 도착하는지.",
                "• 약속 시각 기준: 약속 시각에 맞추려면 몇 시에 나가야 하는지. '몇 분 일찍 도착'만큼 앞당긴 🎯 도착 목표에 맞춰 계산해요.",
                "• 📍 어디 가세요?: 🏢 회사 출근(15분 전)·💼 업무 미팅(10)·🎤 면접·시험(30)·🤝 친구 약속(5)·🎫 행사·공연(20)·🏥 병원(15)·🏫 학교·학원(10)·🚄 기차·고속버스(20) 중 고르면 권장만큼 일찍 도착하게 맞춰요.",
                "• 🚦 지연 대비: 경로에 환승(1회당 2분)·버스(3분)·탈것 3개 이상(2분)이 있으면 그만큼 더 일찍. 예) 9:30 출근 · 버스+지하철 → 15 + 2 + 3 = 20분 → 🎯 9:10 도착 목표 → 집 나설 시각·기상 알람까지 모두 20분 당겨져요.",
                "• 권장값은 일반적인 기준이에요. '약속보다 몇 분 일찍 도착할까요?'에서 직접 바꿀 수 있어요.",
                "• ⏱ 대기 시간: 내 경로의 지하철·버스 구간 아래 '⏱ 대기 3분'을 누르면 바로·1·2·3·5·7·10·15분 중에 골라요 (기본 지하철 3분, 버스 5분).",
                "• 단계마다 몇 시 몇 분인지 보여줘요. 어느 줄이든 눌러서 실제 걸린 시간(분)을 넣으면 노란색 '내 기록'으로 저장돼요.",
                "• 처음엔 추정값이에요: 지하철 역당 약 2분, 버스 시속 약 18km, 대기 버스 5분·지하철 3분, 걷기는 거리로 계산.",
            )),
            DocSection("⏰ 알람 (기상·출발)", listOf(
                "이 앱의 알람은 시각을 직접 정하지 않아요. '약속에 늦지 않으려면 첫 수단을 몇 시에 타야 하는지'에서 거꾸로 계산해요.",
                "• 계산 순서: 📍 약속 시각 − 🛟 여유 = 도착 → 이동 시간 → 🚌🚇 첫 수단 탈 시각 → 대기·걷기 → 🏠 집 나설 시각 → 🌅 아침 준비 → ⏰ 일어날 시각",
                "• 약속 시각과 여유 시간은 '경로'에 속해요. 내 경로의 시간 계획(도착 목표 기준)에서 정하고, 경로를 저장하면 그 시각도 함께 저장돼요.",
                "• 알람 만들기: 메인 [⏰ 알람] → [+ 알람 추가] → 경로 고르기 → 반복·기상 알람·기상벨·출발 알림·이름 → [저장]. 시간을 바꾸려면 알람 편집의 [약속 시각·여유 바꾸기 ▸]로 경로 시간 계획에 가요.",
                "• 편집 화면 하단 [삭제] [취소] [저장]. 저장 안 하고 나가면 버릴지 물어봐요.",
                "• 기상 알람: 잠금 화면에 크게 떠요. [☀️ 일어났어요] / [😴 5분 뒤]. 준비 단계마다 '다음: 👔 옷 입기 10분'.",
                "• 출발 알림: 5분 전 → '지금 나가세요'(첫 수단·정류장 안내). [🚶 추적 시작]을 누르면 바로 추적해요.",
                "• 알람이 안 울리면 알람 목록 맨 위 '알람 점검'에서 ⚠ 항목을 허용하고 [1분 뒤 테스트 알람]으로 확인하세요.",
            )),
            DocSection("🌅 기상 알람: 준비 항목과 날씨", listOf(
                "• 알람 → [+ 알람 추가] → 저장한 경로를 고르면, 그 경로의 약속 시각에서 거꾸로 '집 나설 시각'이 정해져요.",
                "• 아침 준비에서 [+ 🚿 씻기] [+ 🍚 식사] [+ 👔 옷 입기]처럼 할 일을 더하면 그 합만큼 일찍 기상 시각이 자동으로 정해져요. 항목을 누르면 5·10·15·20·30분 중에 고르거나 직접 입력해요.",
                "• 날씨 항목: [+ 🌧 비 오면 15분] [+ ❄️ 눈 오면 30분]을 더하면, 출발 시간대(집 나설 시각 1시간 전~약속)에 비·눈 예보가 있는 날만 그만큼 더 일찍 깨워요. 시간은 눌러서 바꿀 수 있어요.",
                "• 날씨는 첫 정류장·역 위치로 Open-Meteo 예보(무료)를 봐요. 전날 밤 9시와 출발 날 새벽(기상 1시간 반 전)에 확인하고, 인터넷이 안 되면 마지막 확인 결과를 써요.",
                "• 비: 강수 0.3mm 이상, 강수확률 60% 이상, 비 날씨 중 하나 · 눈: 적설 또는 눈 날씨. 눈이면 눈 항목(없으면 비 항목)만큼.",
                "• 준비 항목은 알람마다 따로예요. 출근 알람엔 식사, 주말 알람엔 빼는 식으로 다르게 정할 수 있어요.",
            )),
            DocSection("🤖 아침 준비 스마트 추정", listOf(
                "• 기상 알람에서 '일어났어요'를 누른 시각과, 추적을 시작해 집을 나선 시각을 매일 기록해요.",
                "• 기록이 3번 이상 모이면 최근 10번의 중간값으로 '내 실제 준비 시간'을 추정해요 (가끔 늦잠 잔 날 같은 튀는 값에 덜 흔들려요).",
                "• '기록에 맞춰 자동 조정'을 켜두면 씻기·옷 입기 등 각 항목을 원래 비율대로 늘이거나 줄여서 일어날 시각과 단계별 알림에 반영해요. 예: 계획 30분인데 실제 39분이면 씻기 20→26분, 옷 입기 10→13분.",
                "• 기록은 휴대폰 안에만 저장돼요.",
            )),
            DocSection("🚌 버스 탈 시각 학습 (최근 3일)", listOf(
                "• 첫 수단이 버스면, 추적할 때 그 버스에 실제로 탄 시각을 정류장·노선별로 기록해요. 시속 15km 이상 움직이기 시작한 순간을 잡고, 놓쳤으면 다음 정류장을 지난 시각에서 거꾸로 계산해요.",
                "• 첫날은 기준표(내가 정한 대기 시간)대로 계산하고, 기록이 생기면 최근 3일 기록으로 '평소 타는 버스' 시각을 정해요. 평일과 주말은 따로 배워요.",
                "• 그 버스 2분 전에 정류장에 닿도록 '집 나설 시각'과 기상 시각, 알람이 맞춰져요. 예: 최근 08:11·08:13·08:12에 탔으면 08:11 버스 기준.",
                "• 날마다 몇 분씩 다르면 같은 버스로 묶고 가장 이른 시각을 써서 놓치지 않게 해요. 기록된 버스로는 약속에 늦으면 기준표로 돌아가요.",
                "• 시간 계획과 알람 편집에서 '📊 최근 3일 실제 탑승 기록 기준' 또는 '📋 기준표 · 기록 쌓는 중(1/3)'으로 어디서 나온 시각인지 보여줘요.",
                "• 기록은 [나가요]를 눌러 추적할 때만 쌓이고, 휴대폰 안에만 저장돼요. 사고·공사 같은 그날의 변수는 반영하지 못해요.",
            )),
            DocSection("🛠 관리자 · 기능 테스트", listOf(
                "• 들어가기: 메뉴 → 🔐 관리자. 처음엔 admin 계정의 비밀번호를 만들고, 다음부터는 로그인하면 기능 테스트 화면이 열려요. 로그아웃은 그 화면 맨 아래에서.",
                "• 기상·출발 알람: 실제와 같은 방식으로 3초/30초/10초 뒤 울려요. 화면을 끄고 잠금 화면에 뜨는지 확인하세요.",
                "• 하차·도착 알람: 지금 경로의 마지막 3곳으로 2정거장 전 → 1정거장 전 → 도착 알람을 실제 추적 서비스에서 울려요. '30초 뒤'를 누르고 화면을 꺼서 확인할 수 있어요.",
                "• 알람·알림 볼륨, 무음 모드, 권한, 센서, 예약된 알람, 버스 탑승 기록과 아침 준비 기록도 볼 수 있어요.",
            )),
            DocSection("📍 추적과 하차 알림", listOf(
                "• [추적 시작]을 누르면 GPS로 지금 경로의 어느 역·정류장인지 계속 확인해요.",
                "• 내릴 곳 2정거장 전·1정거장 전에 알리고, 도착하면 알람이 울려요(진동 10회, 약 12초 뒤 저절로 끝). (설정에서 시점 변경)",
                "• 🗣 음성 안내: 알림을 화면에 띄우면서 \"대림역까지 2정거장 남았습니다\", \"다음 역은 대림역입니다\", \"대림역에 도착했습니다\"처럼 말로 알려줘요. 음악은 잠깐 작아지고, 이어폰을 끼면 이어폰으로 들려요. 설정에서 끌 수 있고, 소리를 끄면(🔇) 진동만 와요.",
                "• 버스 ↔ 지하철로 갈아탈 곳에서도 '여기서 내려서 ○○ 타세요'라고 알려줘요.",
                "• 추적을 켜면 '출발 감지 중' 상태로 시작해요. 걷거나 기다리는 동안엔 하차 알림이 울리지 않아요.",
                "• 탄 순간은 자동으로 알아채요: GPS로 정류장·역 확인, 걷기→차량 전환(움직임 인식), 시속 15km 이상 이동(버스), 지하로 내려감(기압 센서). 아무 신호가 없으면 계획한 시각에 탔다고 보고 진행해요.",
                "• 지하에서는 지하철이 역마다 섰다 가는 흔들림을 세고(시험 기능), '시간 계획'의 구간별 시간으로 위치를 추정해요. GPS가 잡히면 바로 보정해요.",
                "• 버스처럼 GPS가 잡히는 구간에서는 오늘의 실제 속도를 계산해서 남은 시간·도착 예정 시각에 반영해요.",
                "• 추정만으로 내릴 곳에 다다르면 '곧 도착 예정, 확인하세요'로 알리고, GPS로 확인되면 그때 도착 알람이 울려요. 추정 알림에는 (예상)이 붙어요.",
            )),
            DocSection("⏱ 계획 대비 진행 알림", listOf(
                "추적 중에 '내 시간 계획'보다 늦어지고 있는지, 앞서 가는지 알려줘요.",
                "• 기준은 고정된 '계획 도착 시각'이에요. 약속이 있으면 약속 − 여유, 없으면 처음 추적을 시작할 때 정한 도착 시각. 경로를 고치거나 추적을 다시 시작해도 바뀌지 않아요.",
                "• 지금 위치에서 남은 시간으로 '도착 예정'을 계산해서, 고정된 계획 도착보다 늦어지는지 빨라지는지 알려줘요.",
                "• 화면: 추적 카드에 '계획보다 3분 늦음 · 약속까지 여유 2분'과 '도착 예정 08:57 · 계획 08:54 (고정) · 남은 시간 23분'이 보여요.",
                "• 가는 도중 추적을 다시 시작하면 GPS로 지금 위치를 확인한 뒤부터 비교해요 (처음부터 출발한 걸로 계산하지 않아요).",
                "• 알림: 차이가 2분 이상 나면 알리고, 그 뒤로는 3분 이상 더 벌어지거나 줄어들 때, 또는 늦음↔빠름이 바뀔 때만 다시 알려요. 다시 계획대로 돌아오면 그것도 알려요.",
                "• 약속에 늦을 상황(예상 도착이 약속 시각보다 늦음)이 되면 진동으로 한 번 더 확실히 알려요.",
            )),
            DocSection("🔍 작동 원리", listOf(
                "【1. 계획 시각표】 시간 계획의 단계별 시간(걷기·대기·탑승·환승, 내 기록 우선)을 이어 붙여 '몇 시에 어디쯤 있어야 하는지'를 만들어요.",
                "  - 도착 목표 기준: 약속 시각 − (총 소요 + 여유) = 나갈 시각에서 시작",
                "  - 나가는 시각 기준(시각 지정): 그 시각에서 시작",
                "  - 지금 출발이면: 처음 추적을 시작한 순간 기준으로 정하고, 같은 이동 중(4시간 안, 도착 전)에는 다시 시작해도 그대로 써요",
                "【2. 지금 어디쯤인지】 여러 신호를 확실한 순서대로 써요.",
                "  ① GPS로 역·정류장 확인 (가장 확실, 다른 추정을 모두 바로잡음)",
                "  ② 지하 역 진입: 역 근처에서 기압이 오르면(지하로 내려감)",
                "  ③ 탑승: 걷기→차량 전환(움직임 인식), 버스는 경로를 따라 시속 15km 이상",
                "  ④ 지하철 정차: 달리다 멈추는 흔들림을 세서 한 역씩 진행(시험 기능)",
                "  ⑤ 시간: 마지막으로 확인된 곳부터 계획 시간만큼 흐르면 다음 역으로 추정",
                "  ⑥ 신호가 전혀 없으면 계획한 시각에 탔다고 보고 진행",
                "【3. 오늘의 속도】 GPS로 3정거장 이상 확인되면 '실제 걸린 시간 ÷ 계획 시간'을 계산해서(예: 1.2 = 20% 느림) 남은 구간에도 적용해요.",
                "【4. 차이 계산】 예상 도착 = 지금 + 남은 시간(계획 × 오늘 속도). 차이 = 예상 도착 − 계획 도착. 출발 감지 전에는 '계획상 탈 시각'이 얼마나 지났는지로 계산해요.",
                "【5. 정확도】 GPS가 잡히는 지상(버스)은 정확하고, 지하에서는 추정이라 1~2분 오차가 있을 수 있어요. 추정으로 계산된 알림에는 (예상)이 붙고, 도착 알람은 GPS로 확인됐을 때만 울려요.",
                "【6. 개인정보】 위치·센서 정보는 모두 휴대폰 안에서만 계산하고 어디에도 보내지 않아요.",
            )),
            DocSection("🛰 자동 추적 (출근·퇴근 함께)", listOf(
                "• 저장 목록 → 오른쪽 위 [🛰 자동 추적] → 출근·퇴근처럼 경로를 여러 개 고르고 요일(평일·매일·주말)을 정한 뒤 [자동 추적 켜기].",
                "• 고른 경로마다 계획 시각(약속 시각에서 거꾸로 계산한 집 나설 시각 5분 전)이 되면 추적이 스스로 시작돼요. 예: 출근 07:45, 퇴근 18:10.",
                "• 한 번에 하나만 추적해요. 계획 시간(시작~약속)이 겹치는 경로는 함께 켤 수 없고, 시작 시각에 이미 다른 추적 중이면 그 회차는 건너뛰고 알려줘요.",
                "• 약속(도착) 시각이 저장된 경로만 고를 수 있어요. 경로를 불러와 시간 계획에서 약속 시각을 정하고 저장하세요.",
                "• 위치를 '항상 허용'하면 화면이 꺼져 있어도 바로 시작, 아니면 시각이 됐을 때 알림을 한 번 눌러 시작해요.",
                "• 그날 이동하지 않으면(40분 동안 출발 없음, 또는 계획 도착 1시간 지남) 자동 추적은 알아서 꺼져요.",
                "• 끄기: 같은 화면에서 체크를 풀고 다시 켜거나 [모두 끄기].",
            )),
            DocSection("⭐ 즐겨찾기", listOf(
                "• 내 경로 옆 ☆를 눌러 지금 경로를 저장해요. 이름(출근, 병원 등)을 붙일 수 있어요.",
                "• 목록에서 누르면 불러오고, ▶를 누르면 바로 추적을 시작해요.",
                "• 경로를 저장하면 그 경로의 약속 시각·여유 시간도 함께 저장돼요. 알람은 [⏰ 알람]에서 이 경로를 골라 만들어요.",
            )),
            DocSection("🔑 버스 인증키 받기", listOf(
                "1. data.go.kr(공공데이터포털)에 가입·로그인",
                "2. '서울특별시_노선정보조회 서비스', '경기도_버스노선 조회'를 각각 검색해서 [활용신청]",
                "3. 마이페이지 → 데이터활용 → 개발계정에서 '일반 인증키' 복사",
                "4. 이 앱의 메뉴 → 설정에 붙여넣기 (한 칸만 넣어도 서울·경기 모두 조회돼요)",
                "• 승인 직후 1~2시간은 '등록되지 않은 키' 오류가 날 수 있어요.",
            )),
            DocSection("🛠 문제 해결", listOf(
                "• 알람이 안 울려요 → 알람 목록 맨 위 '알람 점검'에서 ⚠ 항목을 [허용하기]로 모두 켜고, [🔔 1분 뒤 테스트 알람]으로 화면을 끈 채 확인하세요. 샤오미·삼성 등은 '자동 시작/절전 예외'를 따로 켜야 해요(점검 카드에 안내).",
                "• 알림이 늦거나 안 와요 → 휴대폰 설정 → 앱 → 이 앱 → 알림 허용, 배터리 '제한 없음'으로 바꾸세요.",
                "• 현재 역이 틀려요 → 지하·실내에서는 GPS 오차가 커요. 지상에 나오거나 잠시 기다리면 바로잡혀요.",
                "• 업데이트 설치가 안 돼요 → 저장소 Releases의 APK만 설치하세요. 다른 곳에서 받은 APK와는 서명이 달라요.",
                "• 버스 검색 오류 → 인증키, 승인 상태, 인터넷 연결을 확인하세요.",
            )),
        ),
    )
}

// ===================== 라이선스 · 데이터 출처 · 개인정보 =====================

@Composable
fun AboutScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val version = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: ""
    }
    DocScreen(
        title = "라이선스 · 개인정보",
        intro = "지각노노 v$version · 아래 내용은 초안이에요.",
        expandable = true,
        onBack = onBack,
        sections = listOf(
            DocSection("📄 앱 라이선스 (초안)", listOf(
                "© 2026 daitday. All rights reserved.",
                "이 앱의 소스 코드는 github.com/daitday/subway-apps 에 공개되어 있어요. 배포·수정 조건(오픈소스 라이선스 적용 여부)은 정식 출시 전에 확정할 예정이에요.",
            )),
            DocSection("🧩 오픈소스 라이브러리", listOf(
                "• Kotlin, kotlinx.coroutines — Apache License 2.0",
                "• AndroidX Core·Activity·Lifecycle — Apache License 2.0",
                "• Jetpack Compose (UI, Foundation, Material 3) — Apache License 2.0",
                "• Material Icons — Apache License 2.0",
                "• 기본 기상벨 4종 — 이 앱에서 직접 합성한 소리 (scripts/make_tones.py)",
                "• Google Play 서비스 위치(play-services-location) — Android SDK 라이선스 및 Google API 서비스 약관",
                "Apache License 2.0 전문: www.apache.org/licenses/LICENSE-2.0",
            )),
            DocSection("🗺 데이터 출처", listOf(
                "• 지하철역 위치·노선 연결: © OpenStreetMap contributors, Open Database License(ODbL) 1.0 — www.openstreetmap.org/copyright",
                "  korea-mcp 프로젝트에서 가공한 데이터를 앱 형식으로 변환해 사용해요.",
                "• 버스 노선·정류장: 서울특별시 '노선정보조회 서비스', 경기도 '버스노선 조회' (공공데이터포털 data.go.kr). 각 제공기관의 이용 조건을 따라요.",
                "• 소요 시간은 거리로 계산한 추정값이며 실제 운행과 다를 수 있어요. 실시간 운행 정보가 아니에요.",
            )),
            DocSection("🔒 개인정보 처리방침 (초안)", listOf(
                "1. 수집하는 정보: 이 앱은 회원가입이 없고 개인을 식별하는 정보를 수집하지 않아요.",
                "2. 위치 정보: 현재 역 판단과 주변 역 찾기에만 쓰여요. 휴대폰 안에서만 계산하고 어떤 서버로도 보내거나 저장하지 않아요. 추적을 끄면 위치 사용도 멈춰요.",
                "3. 인터넷 사용: 버스 노선을 검색할 때만 검색어(버스 번호)·노선 ID와 사용자가 입력한 인증키를 서울시·경기도 버스 정보 서버로 보내요. 그 밖의 전송은 없어요.",
                "4. 기기에 저장되는 정보: 경로, 즐겨찾기, 시간 기록, 알림 설정, 인증키. 앱 안에만 저장되고 앱을 지우면 함께 삭제돼요.",
                "5. 광고·분석 도구를 쓰지 않으며 제3자에게 정보를 제공하지 않아요.",
                "6. 권한: 위치(현재 역 확인), 정확한 알람·전체 화면 알림·배터리 최적화 제외(알람이 제시간에 확실히 울리도록), 신체 활동(탑승 자동 감지, 기기 안에서만 사용), 알림(출발·하차 알림), 포그라운드 서비스(화면이 꺼져도 추적), 정확한 알람(정시 출발 알림), 진동, 인터넷(버스 정보), 부팅 완료(알림 다시 예약).",
                "7. 문의: github.com/daitday/subway-apps 의 Issues",
                "시행일: 정식 출시일에 확정 예정",
            )),
        ),
    )
}
