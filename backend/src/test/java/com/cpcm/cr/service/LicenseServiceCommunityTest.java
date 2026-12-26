package com.cpcm.cr.service;

import com.cpcm.cr.mapper.ScanMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 社区模式只影响授权开关，不改变商业模式的 fail-closed 行为。 */
class LicenseServiceCommunityTest {

    @Test
    @DisplayName("社区模式：无需机器码授权即可进入业务功能")
    void communityModeSkipsMachineLicense() {
        ScanMapper mapper = mock(ScanMapper.class);
        LicenseClock clock = mock(LicenseClock.class);
        LicenseService service = new LicenseService(mapper, clock);
        ReflectionTestUtils.setField(service, "licenseMode", "community");

        assertTrue(service.isCommunityEdition());
        assertTrue(service.isActivated());
        verifyNoInteractions(mapper);
    }

    @Test
    @DisplayName("商业模式：无授权记录时仍返回未激活")
    void commercialModeStaysFailClosed() {
        ScanMapper mapper = mock(ScanMapper.class);
        LicenseClock clock = mock(LicenseClock.class);
        LicenseService service = new LicenseService(mapper, clock);
        ReflectionTestUtils.setField(service, "licenseMode", "commercial");
        when(mapper.getLicense()).thenReturn(null);

        assertFalse(service.isCommunityEdition());
        assertFalse(service.isActivated());
    }
}
