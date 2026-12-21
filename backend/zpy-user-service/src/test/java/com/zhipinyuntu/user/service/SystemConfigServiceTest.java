package com.zhipinyuntu.user.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.user.domain.Announcement;
import com.zhipinyuntu.user.domain.DictItem;
import com.zhipinyuntu.user.domain.RiskConfigEntry;
import com.zhipinyuntu.user.domain.SensitiveWord;
import com.zhipinyuntu.user.dto.AnnouncementActiveItem;
import com.zhipinyuntu.user.dto.AnnouncementItem;
import com.zhipinyuntu.user.dto.AnnouncementRequest;
import com.zhipinyuntu.user.dto.BatchSensitiveWordsRequest;
import com.zhipinyuntu.user.dto.BatchSensitiveWordsResponse;
import com.zhipinyuntu.user.dto.CreateDictItemRequest;
import com.zhipinyuntu.user.dto.CreateSensitiveWordRequest;
import com.zhipinyuntu.user.dto.DictItemResponse;
import com.zhipinyuntu.user.dto.DictListResponse;
import com.zhipinyuntu.user.dto.RiskConfigResponse;
import com.zhipinyuntu.user.dto.RiskRulesResponse;
import com.zhipinyuntu.user.dto.SensitiveWordItem;
import com.zhipinyuntu.user.dto.UpdateDictItemRequest;
import com.zhipinyuntu.user.dto.UpdateRiskConfigRequest;
import com.zhipinyuntu.user.dto.UpdateSensitiveWordRequest;
import com.zhipinyuntu.user.repository.SystemConfigRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * SystemConfigService 单测（Mockito 隔离 repository）：
 * 数据字典（列表/新增/改/删/公开启用项）、公告（分页/新建/全量编辑/删除/生效列表、校验 10002）、
 * 风控规则配置读写、敏感词（分页/单增/改/删/批量去重跳过、内部规则接口数据）。
 */
@ExtendWith(MockitoExtension.class)
class SystemConfigServiceTest {

    private static final Instant T0 = Instant.parse("2026-12-21T02:00:00Z");
    private static final long ADMIN_ID = 1L;

    @Mock
    private SystemConfigRepository repository;
    @Mock
    private AdminAuditService adminAuditService;

    private SystemConfigService service;

    @BeforeEach
    void setUp() {
        service = new SystemConfigService(repository, adminAuditService);
    }

    private static DictItem dict(long id, String type, String label, int sortOrder, boolean enabled) {
        return new DictItem(id, type, label, sortOrder, enabled, T0, T0.plusSeconds(60));
    }

    private static Announcement announcement(long id, String title, String type, boolean enabled, int sortOrder) {
        return new Announcement(id, title, "内容-" + id, type, null, enabled, sortOrder, null, null, ADMIN_ID,
                T0, T0.plusSeconds(60));
    }

    private static SensitiveWord word(long id, String word, String category, String level, boolean enabled) {
        return new SensitiveWord(id, word, category, level, enabled, T0, T0.plusSeconds(60));
    }

    private static void expectCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable callable, int code) {
        assertThatThrownBy(callable)
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(code));
    }

    // ------------------------------------------------------------------ 数据字典

    @Test
    void listDicts_all_sortsByTypeCatalogOrderThenSortOrderAndId() {
        // experience 在 catalog 中排在最后；job_category 最早；同类按 sortOrder ASC, id ASC
        when(repository.findDictItems(null)).thenReturn(List.of(
                dict(10, "experience", "应届生", 2, true),
                dict(11, "city", "上海", 2, true),
                dict(12, "job_category", "技术", 1, true),
                dict(13, "city", "北京", 1, true),
                dict(14, "job_category", "产品", 2, true),
                dict(15, "job_category", "设计", 3, true)));

        DictListResponse response = service.listDicts(null);

        assertThat(response.types()).extracting("type")
                .containsExactly("job_category", "industry", "city", "education", "experience");
        assertThat(response.types().get(0).name()).isEqualTo("职位类别");
        assertThat(response.items()).extracting(DictItemResponse::id).containsExactly(12L, 14L, 15L, 13L, 11L, 10L);
        assertThat(response.items().get(0).typeName()).isEqualTo("职位类别");
        assertThat(response.items().get(0).type()).isEqualTo("job_category");
    }

    @Test
    void listDicts_withType_passesFilterAndBlankMeansAll() {
        when(repository.findDictItems("city")).thenReturn(List.of(dict(13, "city", "北京", 1, true)));
        DictListResponse response = service.listDicts(" city ");
        assertThat(response.items()).hasSize(1);
        assertThat(response.types()).hasSize(5);

        when(repository.findDictItems(null)).thenReturn(List.of());
        service.listDicts("  ");
        verify(repository).findDictItems("city");
        verify(repository).findDictItems(null);
    }

    @Test
    void listDicts_invalidType_throws10002() {
        expectCode(() -> service.listDicts("unknown"), 10002);
        verifyNoInteractions(repository);
    }

    @Test
    void createDictItem_success_defaultSortOrderIsMaxPlusOne() {
        when(repository.findDictItemByTypeAndLabel("city", "武汉")).thenReturn(Optional.empty());
        when(repository.maxDictSortOrder("city")).thenReturn(17);
        DictItem created = dict(100, "city", "武汉", 18, true);
        when(repository.insertDictItem("city", "武汉", 18)).thenReturn(created);

        DictItemResponse item = service.createDictItem(ADMIN_ID, new CreateDictItemRequest(" city ", " 武汉 ", null));

        assertThat(item.id()).isEqualTo(100L);
        assertThat(item.type()).isEqualTo("city");
        assertThat(item.typeName()).isEqualTo("城市");
        assertThat(item.label()).isEqualTo("武汉");
        assertThat(item.sortOrder()).isEqualTo(18);
        assertThat(item.enabled()).isTrue();
        assertThat(item.createdAt()).isEqualTo(OffsetDateTime.ofInstant(T0, ZoneId.systemDefault()));
    }

    @Test
    void createDictItem_explicitSortOrder_usedAsIs() {
        when(repository.findDictItemByTypeAndLabel("city", "武汉")).thenReturn(Optional.empty());
        when(repository.insertDictItem("city", "武汉", 3)).thenReturn(dict(100, "city", "武汉", 3, true));

        DictItemResponse item = service.createDictItem(ADMIN_ID, new CreateDictItemRequest("city", "武汉", 3));

        assertThat(item.sortOrder()).isEqualTo(3);
        verify(repository, never()).maxDictSortOrder(anyString());
    }

    @Test
    void createDictItem_invalidTypeOrLabel_throws10002() {
        expectCode(() -> service.createDictItem(ADMIN_ID, new CreateDictItemRequest(null, "武汉", null)), 10002);
        expectCode(() -> service.createDictItem(ADMIN_ID, new CreateDictItemRequest("bad", "武汉", null)), 10002);
        expectCode(() -> service.createDictItem(ADMIN_ID, new CreateDictItemRequest("city", "  ", null)), 10002);
        expectCode(() -> service.createDictItem(ADMIN_ID, new CreateDictItemRequest("city", "名".repeat(51), null)), 10002);
        verifyNoInteractions(repository);
    }

    @Test
    void createDictItem_duplicateLabel_throws10002WithMessage() {
        when(repository.findDictItemByTypeAndLabel("city", "北京"))
                .thenReturn(Optional.of(dict(13, "city", "北京", 1, true)));

        assertThatThrownBy(() -> service.createDictItem(ADMIN_ID, new CreateDictItemRequest("city", "北京", null)))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(10002);
                    assertThat(ex.getMessage()).isEqualTo("该字典项已存在");
                });
        verify(repository, never()).insertDictItem(anyString(), anyString(), anyInt());
    }

    @Test
    void updateDictItem_partialUpdate_keepsUnchangedFields() {
        DictItem existing = dict(5, "city", "武汉", 5, true);
        when(repository.findDictItemById(5L)).thenReturn(Optional.of(existing));
        when(repository.findDictItemByTypeAndLabel("city", "武汉2")).thenReturn(Optional.empty());
        when(repository.updateDictItem(5L, "武汉2", 5, false)).thenReturn(Optional.of(dict(5, "city", "武汉2", 5, false)));

        DictItemResponse item = service.updateDictItem(ADMIN_ID, 5L, new UpdateDictItemRequest(" 武汉2 ", null, false));

        assertThat(item.label()).isEqualTo("武汉2");
        assertThat(item.sortOrder()).isEqualTo(5);
        assertThat(item.enabled()).isFalse();
    }

    @Test
    void updateDictItem_duplicateLabelOfOtherItem_throws10002() {
        when(repository.findDictItemById(5L)).thenReturn(Optional.of(dict(5, "city", "武汉", 5, true)));
        when(repository.findDictItemByTypeAndLabel("city", "北京"))
                .thenReturn(Optional.of(dict(13, "city", "北京", 1, true)));

        assertThatThrownBy(() -> service.updateDictItem(ADMIN_ID, 5L, new UpdateDictItemRequest("北京", null, null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verify(repository, never()).updateDictItem(anyLong(), anyString(), anyInt(), anyBoolean());
    }

    @Test
    void updateDictItem_sameLabelOnSelf_isAllowed() {
        when(repository.findDictItemById(5L)).thenReturn(Optional.of(dict(5, "city", "武汉", 5, true)));
        when(repository.findDictItemByTypeAndLabel("city", "武汉"))
                .thenReturn(Optional.of(dict(5, "city", "武汉", 5, true)));
        when(repository.updateDictItem(5L, "武汉", 6, true)).thenReturn(Optional.of(dict(5, "city", "武汉", 6, true)));

        DictItemResponse item = service.updateDictItem(ADMIN_ID, 5L, new UpdateDictItemRequest("武汉", 6, null));

        assertThat(item.sortOrder()).isEqualTo(6);
    }

    @Test
    void updateDictItem_notFound_throws21007() {
        when(repository.findDictItemById(99L)).thenReturn(Optional.empty());

        expectCode(() -> service.updateDictItem(ADMIN_ID, 99L, new UpdateDictItemRequest("名称", null, null)), 21007);
        verify(repository, never()).updateDictItem(anyLong(), anyString(), anyInt(), anyBoolean());
    }

    @Test
    void deleteDictItem_notFound_throws21007_successDeletes() {
        when(repository.findDictItemById(99L)).thenReturn(Optional.empty());
        expectCode(() -> service.deleteDictItem(ADMIN_ID, 99L), 21007);
        verify(repository, never()).deleteDictItem(anyLong());

        when(repository.findDictItemById(5L)).thenReturn(Optional.of(dict(5, "city", "武汉", 5, true)));
        service.deleteDictItem(ADMIN_ID, 5L);
        verify(repository).deleteDictItem(5L);
    }

    @Test
    void publicDicts_onlyEnabledItemsInFixedTypeOrderWithEmptyLists() {
        when(repository.findDictItems(null)).thenReturn(List.of(
                dict(1, "city", "上海", 2, true),
                dict(2, "city", "北京", 1, true),
                dict(3, "city", "停用城", 0, false),
                dict(4, "job_category", "技术", 2, true),
                dict(5, "job_category", "产品", 1, true),
                dict(6, "education", "本科", 1, true)));

        Map<String, List<String>> dicts = service.publicDicts();

        assertThat(dicts.keySet()).containsExactly("job_category", "industry", "city", "education", "experience");
        assertThat(dicts.get("job_category")).containsExactly("产品", "技术");
        assertThat(dicts.get("industry")).isEmpty();
        assertThat(dicts.get("city")).containsExactly("北京", "上海");
        assertThat(dicts.get("education")).containsExactly("本科");
        assertThat(dicts.get("experience")).isEmpty();
    }

    // ------------------------------------------------------------------ 公告

    @Test
    void listAnnouncements_passesFiltersAndClampsPagination() {
        when(repository.countAnnouncements("BANNER", true, "%双选%")).thenReturn(1L);
        when(repository.findAnnouncements("BANNER", true, "%双选%", 5, 0L))
                .thenReturn(List.of(announcement(7, "双选会", "BANNER", true, 1)));

        PageResult<AnnouncementItem> result = service.listAnnouncements(" BANNER ", "true", " 双选 ", 1, 5);

        assertThat(result.total()).isEqualTo(1L);
        AnnouncementItem item = result.items().get(0);
        assertThat(item.id()).isEqualTo(7L);
        assertThat(item.title()).isEqualTo("双选会");
        assertThat(item.type()).isEqualTo("BANNER");
        assertThat(item.enabled()).isTrue();
        assertThat(item.sortOrder()).isEqualTo(1);
        assertThat(item.createdAt()).isEqualTo(OffsetDateTime.ofInstant(T0, ZoneId.systemDefault()));
    }

    @Test
    void listAnnouncements_blankFiltersAndEmptyResult_skipsListAndClamps() {
        when(repository.countAnnouncements(null, null, null)).thenReturn(0L);

        PageResult<AnnouncementItem> result = service.listAnnouncements("", " ", "  ", 0, 500);

        assertThat(result.total()).isZero();
        assertThat(result.page()).isEqualTo(1);
        assertThat(result.pageSize()).isEqualTo(100);
        verify(repository, never()).findAnnouncements(any(), any(), any(), anyInt(), anyLong());
    }

    @Test
    void listAnnouncements_invalidFilters_throw10002() {
        expectCode(() -> service.listAnnouncements("NEWS", null, null, 1, 10), 10002);
        expectCode(() -> service.listAnnouncements(null, "yes", null, 1, 10), 10002);
        verifyNoInteractions(repository);
    }

    @Test
    void createAnnouncement_defaults_noticeDraftSortZero() {
        Announcement created = new Announcement(9L, "标题", "内容", "NOTICE", null, false, 0, null, null,
                ADMIN_ID, T0, T0);
        when(repository.insertAnnouncement("标题", "内容", "NOTICE", null, false, 0, null, null, ADMIN_ID))
                .thenReturn(created);

        AnnouncementItem item = service.createAnnouncement(ADMIN_ID,
                new AnnouncementRequest(" 标题 ", " 内容 ", null, null, null, null, null, null));

        assertThat(item.id()).isEqualTo(9L);
        assertThat(item.type()).isEqualTo("NOTICE");
        assertThat(item.enabled()).isFalse();
        assertThat(item.sortOrder()).isZero();
        assertThat(item.linkUrl()).isNull();
        assertThat(item.startAt()).isNull();
        verify(repository).insertAnnouncement("标题", "内容", "NOTICE", null, false, 0, null, null, ADMIN_ID);
    }

    @Test
    void createAnnouncement_withLinkAndTimes_passesInstants() {
        OffsetDateTime start = OffsetDateTime.parse("2026-12-21T10:00:00+08:00");
        OffsetDateTime end = OffsetDateTime.parse("2026-12-22T10:00:00+08:00");
        Announcement created = new Announcement(9L, "预告", "内容", "BANNER", "https://example.com/a", true, 5,
                start.toInstant(), end.toInstant(), ADMIN_ID, T0, T0);
        when(repository.insertAnnouncement("预告", "内容", "BANNER", "https://example.com/a", true, 5,
                start.toInstant(), end.toInstant(), ADMIN_ID)).thenReturn(created);

        AnnouncementItem item = service.createAnnouncement(ADMIN_ID,
                new AnnouncementRequest("预告", "内容", "BANNER", " https://example.com/a ", true, 5, start, end));

        assertThat(item.startAt().toInstant()).isEqualTo(start.toInstant());
        assertThat(item.endAt().toInstant()).isEqualTo(end.toInstant());
        assertThat(item.linkUrl()).isEqualTo("https://example.com/a");
    }

    @Test
    void createAnnouncement_invalidLinkUrl_throws10002() {
        for (String link : new String[]{"ftp://x.com/a", "javascript:alert(1)", "example.com", "h".repeat(301)}) {
            expectCode(() -> service.createAnnouncement(ADMIN_ID,
                    new AnnouncementRequest("标题", "内容", "NOTICE", link, null, null, null, null)), 10002);
        }
        verifyNoInteractions(repository);
    }

    @Test
    void createAnnouncement_invalidTimeRange_throws10002WithMessage() {
        OffsetDateTime t = OffsetDateTime.parse("2026-12-21T10:00:00+08:00");
        assertThatThrownBy(() -> service.createAnnouncement(ADMIN_ID,
                new AnnouncementRequest("标题", "内容", "NOTICE", null, null, null, t, t)))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(10002);
                    assertThat(ex.getMessage()).isEqualTo("结束时间必须晚于开始时间");
                });
        expectCode(() -> service.createAnnouncement(ADMIN_ID,
                new AnnouncementRequest("标题", "内容", "NOTICE", null, null, null, t, t.minusHours(1))), 10002);
        verifyNoInteractions(repository);
    }

    @Test
    void createAnnouncement_invalidFields_throw10002() {
        expectCode(() -> service.createAnnouncement(ADMIN_ID,
                new AnnouncementRequest(" ", "内容", null, null, null, null, null, null)), 10002);
        expectCode(() -> service.createAnnouncement(ADMIN_ID,
                new AnnouncementRequest("标".repeat(101), "内容", null, null, null, null, null, null)), 10002);
        expectCode(() -> service.createAnnouncement(ADMIN_ID,
                new AnnouncementRequest("标题", " ", null, null, null, null, null, null)), 10002);
        expectCode(() -> service.createAnnouncement(ADMIN_ID,
                new AnnouncementRequest("标题", "内".repeat(2001), null, null, null, null, null, null)), 10002);
        expectCode(() -> service.createAnnouncement(ADMIN_ID,
                new AnnouncementRequest("标题", "内容", "NEWS", null, null, null, null, null)), 10002);
        verifyNoInteractions(repository);
    }

    @Test
    void updateAnnouncement_fullReplace_keepsEnabledAndSortOrderWhenNull_clearsNullableFields() {
        Announcement existing = new Announcement(9L, "旧标题", "旧内容", "NOTICE", "https://old", true, 7,
                T0, T0.plusSeconds(3600), ADMIN_ID, T0, T0);
        Announcement updated = new Announcement(9L, "新标题", "新内容", "BANNER", null, true, 7,
                null, null, ADMIN_ID, T0, T0.plusSeconds(10));
        when(repository.findAnnouncementById(9L)).thenReturn(Optional.of(existing));
        when(repository.updateAnnouncement(9L, "新标题", "新内容", "BANNER", null, true, 7, null, null))
                .thenReturn(Optional.of(updated));

        AnnouncementItem item = service.updateAnnouncement(ADMIN_ID, 9L,
                new AnnouncementRequest("新标题", "新内容", "BANNER", null, null, null, null, null));

        assertThat(item.title()).isEqualTo("新标题");
        assertThat(item.type()).isEqualTo("BANNER");
        assertThat(item.linkUrl()).isNull();
        assertThat(item.startAt()).isNull();
        assertThat(item.endAt()).isNull();
        assertThat(item.enabled()).isTrue();
        assertThat(item.sortOrder()).isEqualTo(7);
    }

    @Test
    void updateAnnouncement_requiresTypeAndValidatesFields() {
        when(repository.findAnnouncementById(9L))
                .thenReturn(Optional.of(announcement(9L, "旧", "NOTICE", false, 0)));

        expectCode(() -> service.updateAnnouncement(ADMIN_ID, 9L,
                new AnnouncementRequest("标题", "内容", null, null, null, null, null, null)), 10002);
        expectCode(() -> service.updateAnnouncement(ADMIN_ID, 9L,
                new AnnouncementRequest("标题", "内容", "BAD", null, null, null, null, null)), 10002);
        verify(repository, never()).updateAnnouncement(anyLong(), anyString(), anyString(), anyString(),
                any(), anyBoolean(), anyInt(), any(), any());
    }

    @Test
    void updateAnnouncement_notFound_throws21007() {
        when(repository.findAnnouncementById(99L)).thenReturn(Optional.empty());

        expectCode(() -> service.updateAnnouncement(ADMIN_ID, 99L,
                new AnnouncementRequest("标题", "内容", "NOTICE", null, null, null, null, null)), 21007);
    }

    @Test
    void deleteAnnouncement_notFoundAndSuccess() {
        when(repository.findAnnouncementById(99L)).thenReturn(Optional.empty());
        expectCode(() -> service.deleteAnnouncement(ADMIN_ID, 99L), 21007);
        verify(repository, never()).deleteAnnouncement(anyLong());

        when(repository.findAnnouncementById(9L)).thenReturn(Optional.of(announcement(9L, "标题", "NOTICE", true, 0)));
        service.deleteAnnouncement(ADMIN_ID, 9L);
        verify(repository).deleteAnnouncement(9L);
    }

    @Test
    void activeAnnouncements_mapsActiveList() {
        when(repository.findActiveAnnouncements()).thenReturn(List.of(
                announcement(2L, "公告2", "NOTICE", true, 1),
                announcement(1L, "横幅1", "BANNER", true, 2)));

        List<AnnouncementActiveItem> items = service.activeAnnouncements();

        assertThat(items).extracting(AnnouncementActiveItem::id).containsExactly(2L, 1L);
        assertThat(items.get(0).title()).isEqualTo("公告2");
        assertThat(items.get(1).type()).isEqualTo("BANNER");
    }

    // ------------------------------------------------------------------ 风控规则配置

    @Test
    void getRiskConfig_readsBothKeysAndTakesMaxUpdatedAt() {
        when(repository.findRiskConfigEntry("sensitive_enabled"))
                .thenReturn(Optional.of(new RiskConfigEntry("sensitive_enabled", "true", T0)));
        when(repository.findRiskConfigEntry("block_on_high"))
                .thenReturn(Optional.of(new RiskConfigEntry("block_on_high", "false", T0.plusSeconds(60))));

        RiskConfigResponse response = service.getRiskConfig();

        assertThat(response.sensitiveEnabled()).isTrue();
        assertThat(response.blockOnHigh()).isFalse();
        assertThat(response.updatedAt().toInstant()).isEqualTo(T0.plusSeconds(60));
    }

    @Test
    void getRiskConfig_missingKeys_defaultFalseAndNullUpdatedAt() {
        when(repository.findRiskConfigEntry(anyString())).thenReturn(Optional.empty());

        RiskConfigResponse response = service.getRiskConfig();

        assertThat(response.sensitiveEnabled()).isFalse();
        assertThat(response.blockOnHigh()).isFalse();
        assertThat(response.updatedAt()).isNull();
    }

    @Test
    void updateRiskConfig_requiresBothFields() {
        expectCode(() -> service.updateRiskConfig(ADMIN_ID, new UpdateRiskConfigRequest(null, true)), 10002);
        expectCode(() -> service.updateRiskConfig(ADMIN_ID, new UpdateRiskConfigRequest(true, null)), 10002);
        expectCode(() -> service.updateRiskConfig(ADMIN_ID, new UpdateRiskConfigRequest(null, null)), 10002);
        verifyNoInteractions(repository);
    }

    @Test
    void updateRiskConfig_upsertsBothAndReturnsLatest() {
        when(repository.findRiskConfigEntry("sensitive_enabled"))
                .thenReturn(Optional.of(new RiskConfigEntry("sensitive_enabled", "true", T0)));
        when(repository.findRiskConfigEntry("block_on_high"))
                .thenReturn(Optional.of(new RiskConfigEntry("block_on_high", "true", T0)));

        RiskConfigResponse response = service.updateRiskConfig(ADMIN_ID, new UpdateRiskConfigRequest(true, true));

        verify(repository).upsertRiskConfig("sensitive_enabled", "true");
        verify(repository).upsertRiskConfig("block_on_high", "true");
        assertThat(response.sensitiveEnabled()).isTrue();
        assertThat(response.blockOnHigh()).isTrue();
    }

    // ------------------------------------------------------------------ 敏感词

    @Test
    void listSensitiveWords_passesFilters() {
        when(repository.countSensitiveWords("HIGH", false, "%刷单%")).thenReturn(2L);
        when(repository.findSensitiveWords("HIGH", false, "%刷单%", 10, 10L))
                .thenReturn(List.of(word(1L, "刷单兼职", "传销刷单", "HIGH", false)));

        PageResult<SensitiveWordItem> result = service.listSensitiveWords(" 刷单 ", "HIGH", "false", 2, 10);

        assertThat(result.total()).isEqualTo(2L);
        assertThat(result.page()).isEqualTo(2);
        assertThat(result.items().get(0).word()).isEqualTo("刷单兼职");
        assertThat(result.items().get(0).level()).isEqualTo("HIGH");
        assertThat(result.items().get(0).category()).isEqualTo("传销刷单");
    }

    @Test
    void listSensitiveWords_invalidLevelOrEnabled_throw10002() {
        expectCode(() -> service.listSensitiveWords(null, "CRITICAL", null, 1, 10), 10002);
        expectCode(() -> service.listSensitiveWords(null, "high", null, 1, 10), 10002);
        expectCode(() -> service.listSensitiveWords(null, null, "maybe", 1, 10), 10002);
        verifyNoInteractions(repository);
    }

    @Test
    void listSensitiveWords_emptyResultSkipsListQuery() {
        when(repository.countSensitiveWords(null, null, null)).thenReturn(0L);

        PageResult<SensitiveWordItem> result = service.listSensitiveWords(null, null, null, 1, 0);

        assertThat(result.items()).isEmpty();
        assertThat(result.pageSize()).isEqualTo(10);
        verify(repository, never()).findSensitiveWords(any(), any(), any(), anyInt(), anyLong());
    }

    @Test
    void createSensitiveWord_defaultsCategoryAndLevel() {
        when(repository.findSensitiveWordByWordIgnoreCase("刷单")).thenReturn(Optional.empty());
        when(repository.insertSensitiveWord("刷单", "违禁词", "MEDIUM"))
                .thenReturn(word(1L, "刷单", "违禁词", "MEDIUM", true));

        SensitiveWordItem item = service.createSensitiveWord(ADMIN_ID, new CreateSensitiveWordRequest(" 刷单 ", null, null));

        assertThat(item.word()).isEqualTo("刷单");
        assertThat(item.category()).isEqualTo("违禁词");
        assertThat(item.level()).isEqualTo("MEDIUM");
        assertThat(item.enabled()).isTrue();
    }

    @Test
    void createSensitiveWord_customCategoryAndLevel() {
        when(repository.findSensitiveWordByWordIgnoreCase("abc")).thenReturn(Optional.empty());
        when(repository.insertSensitiveWord("abc", "虚假高薪", "HIGH"))
                .thenReturn(word(2L, "abc", "虚假高薪", "HIGH", true));

        SensitiveWordItem item = service.createSensitiveWord(ADMIN_ID, 
                new CreateSensitiveWordRequest(" abc ", " 虚假高薪 ", "HIGH"));

        assertThat(item.category()).isEqualTo("虚假高薪");
        assertThat(item.level()).isEqualTo("HIGH");
    }

    @Test
    void createSensitiveWord_duplicateCaseInsensitive_throws10002WithMessage() {
        when(repository.findSensitiveWordByWordIgnoreCase("ABC")).thenReturn(Optional.of(word(1L, "abc", "违禁词", "MEDIUM", true)));

        assertThatThrownBy(() -> service.createSensitiveWord(ADMIN_ID, new CreateSensitiveWordRequest("ABC", null, null)))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(10002);
                    assertThat(ex.getMessage()).isEqualTo("敏感词已存在");
                });
        verify(repository, never()).insertSensitiveWord(anyString(), anyString(), anyString());
    }

    @Test
    void createSensitiveWord_invalidFields_throw10002() {
        expectCode(() -> service.createSensitiveWord(ADMIN_ID, new CreateSensitiveWordRequest(null, null, null)), 10002);
        expectCode(() -> service.createSensitiveWord(ADMIN_ID, new CreateSensitiveWordRequest("  ", null, null)), 10002);
        expectCode(() -> service.createSensitiveWord(ADMIN_ID, new CreateSensitiveWordRequest("词".repeat(51), null, null)), 10002);
        expectCode(() -> service.createSensitiveWord(ADMIN_ID, new CreateSensitiveWordRequest("词", "类".repeat(21), null)), 10002);
        expectCode(() -> service.createSensitiveWord(ADMIN_ID, new CreateSensitiveWordRequest("词", null, "CRITICAL")), 10002);
        verifyNoInteractions(repository);
    }

    @Test
    void updateSensitiveWord_partialUpdate_keepsUnchangedFields() {
        SensitiveWord existing = word(1L, "旧词", "违禁词", "MEDIUM", true);
        when(repository.findSensitiveWordById(1L)).thenReturn(Optional.of(existing));
        when(repository.updateSensitiveWord(1L, "旧词", "违规收费", "HIGH", false))
                .thenReturn(Optional.of(word(1L, "旧词", "违规收费", "HIGH", false)));

        SensitiveWordItem item = service.updateSensitiveWord(ADMIN_ID, 1L,
                new UpdateSensitiveWordRequest(null, "违规收费", "HIGH", false));

        assertThat(item.word()).isEqualTo("旧词");
        assertThat(item.category()).isEqualTo("违规收费");
        assertThat(item.level()).isEqualTo("HIGH");
        assertThat(item.enabled()).isFalse();
    }

    @Test
    void updateSensitiveWord_renameDuplicate_throws10002_butSameSelfAllowed() {
        when(repository.findSensitiveWordById(1L)).thenReturn(Optional.of(word(1L, "旧词", "违禁词", "MEDIUM", true)));
        when(repository.findSensitiveWordByWordIgnoreCase("新词"))
                .thenReturn(Optional.of(word(2L, "新词", "违禁词", "MEDIUM", true)));

        assertThatThrownBy(() -> service.updateSensitiveWord(ADMIN_ID, 1L, new UpdateSensitiveWordRequest("新词", null, null, null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verify(repository, never()).updateSensitiveWord(anyLong(), anyString(), anyString(), anyString(), anyBoolean());

        when(repository.findSensitiveWordByWordIgnoreCase("旧词"))
                .thenReturn(Optional.of(word(1L, "旧词", "违禁词", "MEDIUM", true)));
        when(repository.updateSensitiveWord(1L, "旧词", "违禁词", "MEDIUM", true))
                .thenReturn(Optional.of(word(1L, "旧词", "违禁词", "MEDIUM", true)));

        SensitiveWordItem item = service.updateSensitiveWord(ADMIN_ID, 1L,
                new UpdateSensitiveWordRequest("旧词", null, null, null));
        assertThat(item.word()).isEqualTo("旧词");
    }

    @Test
    void updateSensitiveWord_notFound_throws21007() {
        when(repository.findSensitiveWordById(99L)).thenReturn(Optional.empty());

        expectCode(() -> service.updateSensitiveWord(ADMIN_ID, 99L, new UpdateSensitiveWordRequest("词", null, null, null)), 21007);
    }

    @Test
    void updateSensitiveWord_invalidCategoryOrLevel_throws10002() {
        when(repository.findSensitiveWordById(1L)).thenReturn(Optional.of(word(1L, "词", "违禁词", "MEDIUM", true)));

        expectCode(() -> service.updateSensitiveWord(ADMIN_ID, 1L, new UpdateSensitiveWordRequest(null, " ", null, null)), 10002);
        expectCode(() -> service.updateSensitiveWord(ADMIN_ID, 1L, new UpdateSensitiveWordRequest(null, null, "BAD", null)), 10002);
        verify(repository, never()).updateSensitiveWord(anyLong(), anyString(), anyString(), anyString(), anyBoolean());
    }

    @Test
    void deleteSensitiveWord_notFoundAndSuccess() {
        when(repository.findSensitiveWordById(99L)).thenReturn(Optional.empty());
        expectCode(() -> service.deleteSensitiveWord(ADMIN_ID, 99L), 21007);
        verify(repository, never()).deleteSensitiveWord(anyLong());

        when(repository.findSensitiveWordById(1L)).thenReturn(Optional.of(word(1L, "词", "违禁词", "MEDIUM", true)));
        service.deleteSensitiveWord(ADMIN_ID, 1L);
        verify(repository).deleteSensitiveWord(1L);
    }

    @Test
    void batchCreateSensitiveWords_dedupesWithinRequestAndSkipsExisting() {
        when(repository.findAllWordLowerSet()).thenReturn(Set.of("已存在"));
        when(repository.insertSensitiveWordIfAbsentIgnoreCase("新词A", "违禁词", "MEDIUM")).thenReturn(1);
        when(repository.insertSensitiveWordIfAbsentIgnoreCase("新词B", "违禁词", "MEDIUM")).thenReturn(1);

        BatchSensitiveWordsResponse response = service.batchCreateSensitiveWords(ADMIN_ID, 
                new BatchSensitiveWordsRequest(List.of("新词A", " 新词A ", "新词B", "  ", "已存在"), null, null));

        assertThat(response.created()).isEqualTo(2);
        assertThat(response.skipped()).isEqualTo(2);
        verify(repository).insertSensitiveWordIfAbsentIgnoreCase("新词A", "违禁词", "MEDIUM");
        verify(repository).insertSensitiveWordIfAbsentIgnoreCase("新词B", "违禁词", "MEDIUM");
    }

    @Test
    void batchCreateSensitiveWords_conflictDuringInsertCountsAsSkipped() {
        when(repository.findAllWordLowerSet()).thenReturn(Set.of());
        when(repository.insertSensitiveWordIfAbsentIgnoreCase("并发词", "虚假高薪", "HIGH")).thenReturn(0);

        BatchSensitiveWordsResponse response = service.batchCreateSensitiveWords(ADMIN_ID, 
                new BatchSensitiveWordsRequest(List.of("并发词"), "虚假高薪", "HIGH"));

        assertThat(response.created()).isZero();
        assertThat(response.skipped()).isEqualTo(1);
    }

    @Test
    void batchCreateSensitiveWords_invalidInputs_throw10002() {
        expectCode(() -> service.batchCreateSensitiveWords(ADMIN_ID, new BatchSensitiveWordsRequest(null, null, null)), 10002);
        expectCode(() -> service.batchCreateSensitiveWords(ADMIN_ID, new BatchSensitiveWordsRequest(List.of(), null, null)), 10002);
        expectCode(() -> service.batchCreateSensitiveWords(ADMIN_ID, 
                new BatchSensitiveWordsRequest(List.of("  ", "\t"), null, null)), 10002);
        List<String> tooMany = new ArrayList<>();
        for (int i = 0; i < 201; i++) {
            tooMany.add("词" + i);
        }
        expectCode(() -> service.batchCreateSensitiveWords(ADMIN_ID, new BatchSensitiveWordsRequest(tooMany, null, null)), 10002);
        expectCode(() -> service.batchCreateSensitiveWords(ADMIN_ID, 
                new BatchSensitiveWordsRequest(List.of("词".repeat(51)), null, null)), 10002);
        expectCode(() -> service.batchCreateSensitiveWords(ADMIN_ID, 
                new BatchSensitiveWordsRequest(List.of("词"), null, "BAD")), 10002);
        expectCode(() -> service.batchCreateSensitiveWords(ADMIN_ID, 
                new BatchSensitiveWordsRequest(List.of("词"), "类".repeat(21), null)), 10002);
        verifyNoInteractions(repository);
    }

    @Test
    void internalRiskRules_returnsFlagsAndEnabledWords() {
        when(repository.findRiskConfigEntry("sensitive_enabled"))
                .thenReturn(Optional.of(new RiskConfigEntry("sensitive_enabled", "true", T0)));
        when(repository.findRiskConfigEntry("block_on_high"))
                .thenReturn(Optional.of(new RiskConfigEntry("block_on_high", "true", T0)));
        when(repository.findEnabledSensitiveWords()).thenReturn(List.of(
                word(1L, "刷单兼职", "传销刷单", "HIGH", true),
                word(2L, "躺赚", "夸大承诺", "MEDIUM", true)));

        RiskRulesResponse response = service.internalRiskRules();

        assertThat(response.sensitiveEnabled()).isTrue();
        assertThat(response.blockOnHigh()).isTrue();
        assertThat(response.words()).hasSize(2);
        assertThat(response.words().get(0)).isEqualTo(new RiskRulesResponse.RiskRuleWord("刷单兼职", "传销刷单", "HIGH"));
        assertThat(response.words().get(1)).isEqualTo(new RiskRulesResponse.RiskRuleWord("躺赚", "夸大承诺", "MEDIUM"));
    }

    @Test
    void internalRiskRules_missingConfig_defaultsFalse() {
        when(repository.findRiskConfigEntry(anyString())).thenReturn(Optional.empty());
        when(repository.findEnabledSensitiveWords()).thenReturn(List.of());

        RiskRulesResponse response = service.internalRiskRules();

        assertThat(response.sensitiveEnabled()).isFalse();
        assertThat(response.blockOnHigh()).isFalse();
        assertThat(response.words()).isEmpty();
    }

    // ------------------------------------------------------------------ 管理审计（M8 M8-4）

    @Test
    void audit_dictMutations_recordEventsWithTypeLabelAndId() {
        when(repository.findDictItemByTypeAndLabel("city", "武汉")).thenReturn(Optional.empty());
        when(repository.maxDictSortOrder("city")).thenReturn(17);
        when(repository.insertDictItem("city", "武汉", 18)).thenReturn(dict(100, "city", "武汉", 18, true));
        service.createDictItem(ADMIN_ID, new CreateDictItemRequest("city", "武汉", null));
        verify(adminAuditService).record(ADMIN_ID, AdminAuditService.ACTION_DICT_CREATED, 100L, "city: 武汉");

        when(repository.findDictItemById(5L)).thenReturn(Optional.of(dict(5, "city", "武汉", 5, true)));
        when(repository.findDictItemByTypeAndLabel("city", "武汉2")).thenReturn(Optional.empty());
        when(repository.updateDictItem(5L, "武汉2", 5, false))
                .thenReturn(Optional.of(dict(5, "city", "武汉2", 5, false)));
        service.updateDictItem(ADMIN_ID, 5L, new UpdateDictItemRequest(" 武汉2 ", null, false));
        verify(adminAuditService).record(ADMIN_ID, AdminAuditService.ACTION_DICT_UPDATED, 5L, "city: 武汉2");

        when(repository.findDictItemById(6L)).thenReturn(Optional.of(dict(6, "job_category", "技术", 1, true)));
        service.deleteDictItem(ADMIN_ID, 6L);
        verify(adminAuditService).record(ADMIN_ID, AdminAuditService.ACTION_DICT_DELETED, 6L, "job_category: 技术");
    }

    @Test
    void audit_announcementMutations_recordEventsWithTitleAndId() {
        Announcement created = new Announcement(9L, "标题", "内容", "NOTICE", null, false, 0, null, null,
                ADMIN_ID, T0, T0);
        when(repository.insertAnnouncement("标题", "内容", "NOTICE", null, false, 0, null, null, ADMIN_ID))
                .thenReturn(created);
        service.createAnnouncement(ADMIN_ID,
                new AnnouncementRequest("标题", "内容", null, null, null, null, null, null));
        verify(adminAuditService).record(ADMIN_ID, AdminAuditService.ACTION_ANNOUNCEMENT_CREATED, 9L, "标题");

        Announcement updated = new Announcement(9L, "新标题", "新内容", "BANNER", null, true, 7, null, null,
                ADMIN_ID, T0, T0);
        when(repository.findAnnouncementById(9L))
                .thenReturn(Optional.of(announcement(9L, "旧标题", "NOTICE", true, 7)));
        when(repository.updateAnnouncement(9L, "新标题", "新内容", "BANNER", null, true, 7, null, null))
                .thenReturn(Optional.of(updated));
        service.updateAnnouncement(ADMIN_ID, 9L,
                new AnnouncementRequest("新标题", "新内容", "BANNER", null, null, null, null, null));
        verify(adminAuditService).record(ADMIN_ID, AdminAuditService.ACTION_ANNOUNCEMENT_UPDATED, 9L, "新标题");

        service.deleteAnnouncement(ADMIN_ID, 9L);
        verify(adminAuditService).record(ADMIN_ID, AdminAuditService.ACTION_ANNOUNCEMENT_DELETED, 9L, "旧标题");
    }

    @Test
    void audit_updateRiskConfig_recordsConfigBooleanFlags() {
        when(repository.findRiskConfigEntry("sensitive_enabled"))
                .thenReturn(Optional.of(new RiskConfigEntry("sensitive_enabled", "true", T0)));
        when(repository.findRiskConfigEntry("block_on_high"))
                .thenReturn(Optional.of(new RiskConfigEntry("block_on_high", "false", T0)));

        service.updateRiskConfig(ADMIN_ID, new UpdateRiskConfigRequest(true, false));

        verify(adminAuditService).record(ADMIN_ID, AdminAuditService.ACTION_RISK_CONFIG_UPDATED, null,
                "sensitiveEnabled=true, blockOnHigh=false");
    }

    @Test
    void audit_sensitiveWordMutations_recordEvents() {
        when(repository.findSensitiveWordByWordIgnoreCase("刷单")).thenReturn(Optional.empty());
        when(repository.insertSensitiveWord("刷单", "违禁词", "MEDIUM"))
                .thenReturn(word(1L, "刷单", "违禁词", "MEDIUM", true));
        service.createSensitiveWord(ADMIN_ID, new CreateSensitiveWordRequest(" 刷单 ", null, null));
        verify(adminAuditService).record(ADMIN_ID, AdminAuditService.ACTION_SENSITIVE_WORD_CREATED, 1L, "刷单");

        when(repository.findSensitiveWordById(1L)).thenReturn(Optional.of(word(1L, "旧词", "违禁词", "MEDIUM", true)));
        when(repository.updateSensitiveWord(1L, "旧词", "违规收费", "HIGH", false))
                .thenReturn(Optional.of(word(1L, "旧词", "违规收费", "HIGH", false)));
        service.updateSensitiveWord(ADMIN_ID, 1L, new UpdateSensitiveWordRequest(null, "违规收费", "HIGH", false));
        verify(adminAuditService).record(ADMIN_ID, AdminAuditService.ACTION_SENSITIVE_WORD_UPDATED, 1L, "旧词");

        when(repository.findSensitiveWordById(2L)).thenReturn(Optional.of(word(2L, "躺赚", "夸大承诺", "MEDIUM", true)));
        service.deleteSensitiveWord(ADMIN_ID, 2L);
        verify(adminAuditService).record(ADMIN_ID, AdminAuditService.ACTION_SENSITIVE_WORD_DELETED, 2L, "躺赚");
    }

    @Test
    void audit_batchCreateSensitiveWords_recordsCreatedAndSkipped() {
        when(repository.findAllWordLowerSet()).thenReturn(Set.of("已存在"));
        when(repository.insertSensitiveWordIfAbsentIgnoreCase("新词A", "违禁词", "MEDIUM")).thenReturn(1);
        when(repository.insertSensitiveWordIfAbsentIgnoreCase("新词B", "违禁词", "MEDIUM")).thenReturn(1);

        service.batchCreateSensitiveWords(ADMIN_ID,
                new BatchSensitiveWordsRequest(List.of("新词A", "新词B", "已存在"), null, null));

        verify(adminAuditService).record(ADMIN_ID, AdminAuditService.ACTION_SENSITIVE_WORDS_BATCH, null,
                "created=2, skipped=1");
    }

    @Test
    void audit_failedMutations_doNotRecordAuditEvents() {
        when(repository.findDictItemById(99L)).thenReturn(Optional.empty());
        expectCode(() -> service.deleteDictItem(ADMIN_ID, 99L), 21007);
        expectCode(() -> service.updateRiskConfig(ADMIN_ID, new UpdateRiskConfigRequest(null, true)), 10002);
        expectCode(() -> service.createSensitiveWord(ADMIN_ID, new CreateSensitiveWordRequest("", null, null)), 10002);
        verifyNoInteractions(adminAuditService);
    }
}
