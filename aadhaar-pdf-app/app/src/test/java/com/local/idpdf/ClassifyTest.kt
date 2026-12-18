package com.local.idpdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Text as the on-device reader returns it for each kind of picture (Telugu is not read). */
class ClassifyTest {

    @Test
    fun front() {
        val t = "GOVERNMENT OF INDIA\nGurala Govinda Rao\n/Year of Birth : 1986\n/ Male\n4059 0817 1682"
        assertEquals(Slot.FRONT, Orientation.classify(t))
        val t2 = "Government of India\nBaireddi Bharathi\n/DOB: 20/08/1993\n/FEMALE\n8570 5391 3317\nVID : 9123 6749 8940 6240"
        assertEquals(Slot.FRONT, Orientation.classify(t2))
    }

    @Test
    fun back() {
        val t = "UNIQUE IDENTIFICATION AUTHORITY OF INDIA\nAddress: S/O Chinnaappanna,\n000, Chakadi Veedhi,\n" +
            "Veeraghattam, Srikakulam,\nAndhra Pradesh, 532460\n1947\nhelp@uidai.gov.in www.uidai.gov.in"
        assertEquals(Slot.BACK, Orientation.classify(t))
        val t2 = "Unique Identification Authority of India\nAddress:\nD/O Ramarao, 10-220, Duba veedhi,\n" +
            "Palakonda, Srikakulam,\nAndhra Pradesh - 532440\n8570 5391 3317\nVID : 9123 6749 8940 6240"
        assertEquals(Slot.BACK, Orientation.classify(t2))
    }

    @Test
    fun stamp() {
        val t = "\"I/we accept the terms and conditions\nfound in the online subscriber agreement\nform Dt.......12-11-26"
        assertEquals(Slot.SIGN, Orientation.classify(t))
    }

    /** e-Aadhaar letter / both sides in one picture -> used as the front, flagged as both sides. */
    @Test
    fun bothSidesGoesToFront() {
        val eAadhaar = "Enrolment No.: 1234/56789/01234\nTo\nGurala Govinda Rao\nS/O Chinnaappanna\n" +
            "Your Aadhaar No. :\n4059 0817 1682\nGovernment of India\nGurala Govinda Rao\nYear of Birth : 1986\nMale\n" +
            "Unique Identification Authority of India\nAddress: S/O Chinnaappanna, Veeraghattam\nhelp@uidai.gov.in"
        assertEquals(Slot.FRONT, Orientation.classify(eAadhaar))
        assertTrue(Orientation.isBothSides(eAadhaar))
        val bothSides = "GOVERNMENT OF INDIA\nBaireddi Bharathi\nDOB: 20/08/1993\nFEMALE\n8570 5391 3317\n" +
            "Unique Identification Authority of India\nAddress:\nD/O Ramarao, Palakonda\n1947"
        assertEquals(Slot.FRONT, Orientation.classify(bothSides))
        assertTrue(Orientation.isBothSides(bothSides))
    }

    @Test
    fun unknown() {
        assertNull(Orientation.classify(""))
        assertNull(Orientation.classify("hello world 1234"))
    }
}
