package uk.co.aaronburt.satellite.testing

import java.util.Base64

/**
 * Throw-away certificates for mutual-TLS tests, valid for 100 years, so no test
 * ever starts failing because a fixture expired. They protect nothing: the
 * private keys are public.
 *
 * - [CA_PEM] signed [SERVER_P12] (`CN=localhost`, SAN `localhost`/`127.0.0.1`) and [CLIENT_P12].
 * - [OTHER_CA_PEM] and [ROGUE_P12] come from a different CA that [CA_PEM] does not trust.
 * - [NO_KEY_P12] holds the client certificate without its private key.
 *
 * Every archive uses [PASSWORD].
 */
object TlsFixtures {
    const val PASSWORD = "changeit"
    const val CLIENT_COMMON_NAME = "satellite-test-client"

    val CA_PEM: String = pem(
        "MIIDGzCCAgOgAwIBAgIUYv/yDV17YCMp+re2p6SwXfvaQN8wDQYJKoZIhvcNAQEL" +
            "BQAwHDEaMBgGA1UEAwwRU2F0ZWxsaXRlIFRlc3QgQ0EwIBcNMjYxMjA2MDg0NDQ3" +
            "WhgPMjEyNjExMTIwODQ0NDdaMBwxGjAYBgNVBAMMEVNhdGVsbGl0ZSBUZXN0IENB" +
            "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEA00+mBOpYzOfw9hK4/S5F" +
            "6sw9fh2Vrneb2U9anoNItj01v7u1dm8iGDUpN0/WL5EFNKrCLYU7cTBMcwXfL2DT" +
            "wjgiFCGnRUXmDNwJl5sm6+Ppacqynr2QnSapYljFvddiyUdMuvPup0XVy9i8nIbe" +
            "9IlS0AqWvPUrVQDfnnSEqLjg3aUdHDIuLrsGY3JJGQQ9rKnEgkSsFdHsvIYwaYrp" +
            "GPBqZvug41lSG8ed07c1BezgHOuZbAHttjOmoIh6g/fWn4pyvwXCWkXv7nIb4Oj0" +
            "OVK+e7ftUTX7KlB/HHKOeempTgpd/3BpRHLcPrl9y8DDpfix+6vsxS++gmYHOnhZ" +
            "vwIDAQABo1MwUTAdBgNVHQ4EFgQUsELyn6O2h5uKPxyvGnOpEcsQ1UEwHwYDVR0j" +
            "BBgwFoAUsELyn6O2h5uKPxyvGnOpEcsQ1UEwDwYDVR0TAQH/BAUwAwEB/zANBgkq" +
            "hkiG9w0BAQsFAAOCAQEAm5w4heXPPvK7HlPsrfOaTJq3eo11YCxDVy7URdDmM+vP" +
            "kD8DZSNXVx76NMaxmDHRGlhbt/LhJmDbNEQ9R7rf6Yws3us32eJR6gpdkxkBJC/A" +
            "lqn97Llv41ZecMDN85PAYHf/t+u8rMVpHq0bDo0nnAsynHRwp2clh1+RHJCOFdHr" +
            "s1+i8+iTFhFp0F8+xoRgKTUsiJ63Uulag9yXPT0KotqPQzeBmc/KEiwyleY8cX8H" +
            "6m5eH49oVbY+zLCVlL+AXZZ1QdwCIABl4wv6mm985j4P9/+IB0feaUz9kYPIsq0s" +
            "5e0eW7d74SHXJe+P7QoF1pWdsc1H5vX0wqACk3XL/g=="
    )

    val OTHER_CA_PEM: String = pem(
        "MIIDCTCCAfGgAwIBAgIUKj8wCy/953+fqxI0dY2UxkEFjfkwDQYJKoZIhvcNAQEL" +
            "BQAwEzERMA8GA1UEAwwIUm9ndWUgQ0EwIBcNMjYxMjA2MDg0NDQ3WhgPMjEyNjEx" +
            "MTIwODQ0NDdaMBMxETAPBgNVBAMMCFJvZ3VlIENBMIIBIjANBgkqhkiG9w0BAQEF" +
            "AAOCAQ8AMIIBCgKCAQEA3mscbO3M+62SaWNPHOLFmJqBKiTFWl2HJYwoICpNM9bN" +
            "s4ULtd9zfN/zSlXjQp4TwDSAxK8gMDQnLXokKGWRKIbtOYceTR9iucqIvZ4T1d/V" +
            "l4zRED+Jp+QlLzSvwALGl9F1Qbu2jMrIrikIICNCX2tu3+WuPdQh9cCFlSfvUSe+" +
            "TyrkxC+/ax+vpJsl+n00N3zkbksvLj43CzVzcamAorV7bGDcFgP+lBkaXIO6jt3P" +
            "UJ9R5DbVpWZu22Mh1+yPgqIJ7AecU0cftUi4WyWd9retefKByJovTtHzprZMM8ad" +
            "RZtkQfLBIEfm3TRm1QDXUWyQxlQfOzuxpC48OG1atwIDAQABo1MwUTAdBgNVHQ4E" +
            "FgQUr5JN1ElhyUwU8eVakASrVkPM+cwwHwYDVR0jBBgwFoAUr5JN1ElhyUwU8eVa" +
            "kASrVkPM+cwwDwYDVR0TAQH/BAUwAwEB/zANBgkqhkiG9w0BAQsFAAOCAQEAUB+6" +
            "TokfZqWeYU+I8U71SHpjjEOH6OrpxXnCxEunFhSDwhhW/5cZoQERm4AkydhigS5f" +
            "d2yr/yAtzebnWnd0Zrp9PDA8uzj6Ksg5ynMNB1DENKQ8e6wYRNXha1A/URQExwxL" +
            "Dfo2zAHd1B4BRm2ckG1GOCBGH0oBPWOtxnXRWPw75H05fSwAWmIzrEErNUEGqG95" +
            "1cHjpR3aUBM1veB2zhys9DspiiFBg95iMWOpHanqddEQSCS8Ro1r/w/zklF04PW2" +
            "gLfU9rAsEYxk/3K9Kf19FhQUqm0zLBGXyfntirprX4iR+Clg+CKTzVKr4O5Sd+Ds" +
            "X3TpxVgtrsS28VCh+w=="
    )

    val CLIENT_P12: ByteArray by lazy {
        Base64.getDecoder().decode(
            "MIIJngIBAzCCCWQGCSqGSIb3DQEHAaCCCVUEgglRMIIJTTCCA+cGCSqGSIb3DQEH" +
                "BqCCA9gwggPUAgEAMIIDzQYJKoZIhvcNAQcBMBwGCiqGSIb3DQEMAQMwDgQIwVt9" +
                "K8ygd4ECAggAgIIDoCWl74TjUcMR+cbIr71rWTreFy48t1BpE6ER5e6g8W4P1UoK" +
                "o6+1fcepf7gnEA9oZLDi332vj9T8WbwtvgvELae0LYLC005Ck6Ow48roxcifjyK/" +
                "i3XGHeqxtfy5mBuIsRS8Twe+Dt62FWxtj6GOyZGwnE2ttmBHRfwlWOgGaD+X7AYc" +
                "VLMA2xmFzcg3L9obcTbRGlHsiSn22MuPkyUNiY+X6TP8MYbOjwWCJYRGJGxNqg2I" +
                "prlNJVMvp2bt6CMGi1Qu3h7dwPDrMGDkhu1MZW83bWbH8v6D0wkdcfyOBhL+mBw/" +
                "eamPjGQBzxSTYKH4jYJQu0v9iSpEUwuy4EnIG/hayRYQJxu9beiq9hzi2K8o5B6R" +
                "loeKiii/Ms4/kDHvM4Dcm33ve2Oeo5zzfmh4qDDkG6tcLP3itpyKE+b2pU35UMce" +
                "xj3TL0nzfYiPiv1qqaoJ5E8NX2Rocuw/pqmfALYyubKXr0zQ+SXvGxWMs/dAXdSL" +
                "MXX/g+iFvtvVDFQmGZk7/mWbBv6COK9zeRuSP9tyjpAiMPkYflqDX1XgmWe92tuX" +
                "rLqEucI2GM43+bg40j3DCOBBEOVCzTlR0UVQTSSRkjjM9jPEXd9qdv1oobtPG2hY" +
                "HdWg+Lh0ERkLDmHP116cQUKxvgwrXgB4upp/72umWA/XQRXM/EN/mtoNg7NNvPqj" +
                "YTwtbCE5q4FBN+YLe5OgSzngMXEXYVEuhvUrYKaS50R51/0ng0gzijTEl2EDM/ao" +
                "hb3Ej63BG3kNTe5r/DXdoQ6N3vQHQlGeiLOO0TRw1j+AisVhX2NASVtHFt7VGYit" +
                "muX5ZGXJ17hmMXLPooK8QvzAHmczOmQW8SR15Qah3TRFkfWU6VzU/D+sp/6D0gY4" +
                "Zak0lZY7tqu3T5maxwhm/tspzEW/iVht8PbreQYA1x2v78q5+OM6+qdb2a6eqJdr" +
                "o1CIHeFrt60C3edktwltkx9H25qSfjyL2eU50AAR4UVgGjBucWvcsUqbBLCU6Kg8" +
                "oAFis6510mFHbGSUpbAC1FqK79uDOqzZeWaCZjTtsjVyfl4JIC3yMFjfNGfAX9kk" +
                "CU8MWOtruVTdz3uF/xnY9xpBb/MjwguyuhNTnHsjCSPGP7oeflG/zVQLUEzedCEJ" +
                "G2LLH90yFHqzqyyBgDTSclvqDpmpbbliX0Zr+lIs+VaWHdcnnfrtVy4/oejf1Bw3" +
                "anoIZ4kKEpy/vpjRaiAtei2lPNuAWBYhHFk7GfgwggVeBgkqhkiG9w0BBwGgggVP" +
                "BIIFSzCCBUcwggVDBgsqhkiG9w0BDAoBAqCCBO4wggTqMBwGCiqGSIb3DQEMAQMw" +
                "DgQI/H6S94k2recCAggABIIEyKzcdnxPO3X5XCqy9CCOv50Upr/mST0vxbgAYLpx" +
                "KBmoUSSV4WbhsUVlox5HIZLQ6/4TsrwCuS/V4Hro7L6KV0hxNiy8+ND13blXFhTB" +
                "wA4nfxddorls+GLNmYaIOdNFVsLy/UPttpKEe7PTrMLtfrMXVLmgzllewHPHvYsA" +
                "OztQTZy3HE29T1PEmiRqwQZaLBSmkSPIRWiMxnLdFx5QcFk8/6gJv4zFQNWNUeyE" +
                "R/6LlUHAFjSDzTup9FUiiIt3ma89V1JitF8obctpEBAgXvcQDb/hrBMH8+XLdjih" +
                "311hs2lmEIf2KcY5IsDi35mQdGGfWGFWgu42cOGmnzsK9cDq12Aoc7nCWntc5X8R" +
                "eFIBdNu+9pWmxHqQYCv3kOwWhTq6OnLrNYYNC8T56AwF4tyHG6NHv07FfVAKPKUZ" +
                "tnUDPmTJJM5hZQJRs2knyTWLgJiZFSX37XzA3h+EqJTOfUBNdKpAgEE+gCv1Hp/o" +
                "sjB1Tmn5+cjw/iDSO1ZFYAusjuT5WuLv+lxn/gGj4Eqn3Q5QXX3s/yYZd+lNSJEQ" +
                "qMdn6tQbf/ZRf+N9qkeHwVA7/DCI0om8YNnKzprPz/oeIPRF19EedWU9tJeevtA9" +
                "HKEZfhQGjM94guhPSbFLArpsa0Ry1vEm620Yt46pYk6JQSWrKBs4nUMAT8fVuPXr" +
                "kePFTlCtMeMr8h43qibpd9VN8Xd/w6YjOSVG1OhuL60yMP317v27T/L3XVTEYkN8" +
                "ueZ5a1BNb1h5uyg8M2dHHgy4rhmjZ3vxDnfwad3DmjT11ZypGUXBfgWk+pgWRvQ4" +
                "EeX9aPOojoKe8VZr6WloAO2t8vptSFp0XmZJ89ZpGxe7i/ljdPqYqM9vq4zaQaRT" +
                "4Sl7oS1sWwMwBb7u333VOXMNeV52RgSh8oxytw0lmLKVLCeJaA3SY9M16/Rk8JmW" +
                "V+uRdg27n1wCtWVgycNq9/+WirJjedMiw9ioF4tghtEIGEZ7W0CdfjsoHmWKXtFb" +
                "G9m+uSEz/C1n96mrkjfoSK3xiFBowYg0gAZw5SFou6rvrqH5ScbiQk5v5g/DyLrS" +
                "AnR9vQM8BG6Z5TguTujHAtILtsqFwYvFpi5EP+aBcpoeenoqrCAKmHEcppfYLXZG" +
                "4oHe1jzyV3TVOfQpO6+JPxeVSI6ymhIF0bbCyyscmBRC3qaBIiKLYao/BJnDtXPF" +
                "Z+B/E3ZBOl6Eg7eF9E0AOxvvXJZPa0yPQaHJq2xR43p/8zL9w44bVzILvghVtwsp" +
                "7FP4WeXIERQSXXpHuF82aER75QE8xhqPczaCoeO2KGn7WAySlNiN+6Z56yGkCk7m" +
                "64+yCMWOUYjGmV7CWsArisKVthvY98j8h2Z9K6qVcXIy7WJMgJNwSXNsAjpVGsq0" +
                "8CnxpooJcOUqvPl42DOrq+03w7Kii2h//9vc/UIoYsqIKtSwGRrMWvtNbIluRJKe" +
                "O0NG+c3AwnsXGy0aN2Yvg8Qp4LEBliYOmiZpLv4EBexli5jEZNyxecfXGPT+JhdS" +
                "JaaH2CnPEHV+jS0uZvLv3qT1rYuXNUn7ee+LQmJNw1+jVVxbPrsxUc9sUsGDOs7f" +
                "4bPdEdEjbRmn8kTZRhJBEEQ5CpFoUlvbEFzJRLETiSiLzOUhs2Gu5xnmgzFCMBsG" +
                "CSqGSIb3DQEJFDEOHgwAYwBsAGkAZQBuAHQwIwYJKoZIhvcNAQkVMRYEFLPSHfSV" +
                "L3ykaagLEqIts0PYNOqBMDEwITAJBgUrDgMCGgUABBQsveOaLL6iLEPD5y3rNIFN" +
                "hNOtBgQI8R+O5OEqiGYCAggA"
        )
    }

    val SERVER_P12: ByteArray by lazy {
        Base64.getDecoder().decode(
            "MIIM/gIBAzCCDMQGCSqGSIb3DQEHAaCCDLUEggyxMIIMrTCCB0cGCSqGSIb3DQEH" +
                "BqCCBzgwggc0AgEAMIIHLQYJKoZIhvcNAQcBMBwGCiqGSIb3DQEMAQMwDgQIti8L" +
                "XXnUCP8CAggAgIIHAN3SY4Y40Mowe1ZP3KB1tu/KyB9dpTsYJHJlTjiYiZ4AaHGu" +
                "xcIs9CTVYscOI0NnZPxtQPpwTb1q9K1E5AmNgMLD5WFHGLTIJopMggClAPbYITgY" +
                "zdAheeiH5gGSJjREuUKGlut82bpmpG+w0EaPU9jf3a47PMgWrHBbNWWATXI0ecak" +
                "8Q4HoOCfXZl+HLsHIbos+UAr02bKuNFNHBMzqann8r9QzWFjizc/PvBrApqZOrC5" +
                "z89Lso0VmtWSn+zgtiWnOChau8/zA1BpjGOuVFj7TsArVN0OiM9h3AtDPL4U1d5y" +
                "w+S3ETLsmhQrBSbO0sde8x/o+LXHC7Vv53/S1FncAeRr35/zdO3T3/PvlCYu/KzV" +
                "CZed3e0jzZRB6At0/EWbC3s5g85I91aSuQhfvz2TJxbnws5zEaLNEp2Bkbeyr0WR" +
                "ITBuCPn4gDPQzK+ihpe1mdYmFQP4hGeybSO0v6a8hXUQ0hK4KmBv0qtqr73R8uR9" +
                "vGYQbAoXps2p5ydA2UpmhhiY338twKm9hNwKwCYnqla6crn4XtzVLB/ZyQ0n3Hj7" +
                "WAbYRZKI/WS3uyrm6jDO9MEVFI5bd1taYQo+M7fHhYdv1xTwhCBN35z4/kk8Cs/d" +
                "GTtp/q0PM/kF2JpuVP5nS2hDwghA9QyKq1yMK3gfj1GuPlofFs1SzdAOUmRxrX5o" +
                "IUcJzPx8Q/8wIkRbi3uBha0SGkK57ibJRWuAzIIItoZcIf58eMigAvyhmGSU8WOV" +
                "xAQoxLeHdrk7iN8wKaAraC6wRtrh8lY56B8MyZEkrOXqvOV0KWay4rJBLzcYh6gZ" +
                "xyvldOS11qCBvxCpnYF6jqKkp7+Twn1QlNuC7V8q9z4/K7K8fGW0BDcFply3q7aD" +
                "hxG4TjfF98PsJELPDWyhAJpKywhm57m1kFcilo7Ndftlxyh+1Arykb/PvpS85SMw" +
                "Uty2SyIwK/MpiyrwunZ6OfgmFd94k9uxXYnxS8XB5np7O8/d3nnWA6QF7yx12OIi" +
                "sdAYviDYLD75Hu9zDT+9WhngvEEYI86FQ0iEXb5glR4LJJ8jKKPIjpkdvugB4BK+" +
                "nmfMrvuJQbCCEUs5QJwXWU+5+FqMfgn6/T2k9aHwJjWi9UYjL2gfDkgPCqvxklBw" +
                "qjrO5pZ04iareG/eBZGlPecIoH7LvDMftWyvRoNQuEKsExsEIdX4DuKGgZTd9+yO" +
                "aESxRL9bSPptZR9aPjM0lI4ZiyTfs6ESXnw12XD4FG6zwh5ZwjwIOsASbJyr8quQ" +
                "qdn66xOLarjHaWRdIxs0lLcRQCRwuCFpxfDnxxFgM0HWbtlXrfqjijZfJkfMTtNZ" +
                "l3pPPZSxxlrR/uGyG9X/ATqTCFErSagPNj3w5BcvqBeuMhUkWwZPDdjblqdK6A78" +
                "yiW8/7XgN72kkGKAdUFB7lIwd2w/8TzeMoyKAign4WLAvGUaf3h2XRL7e7MKimyb" +
                "iao2Arux5VBAMPC2pk+rwGAR5RJnuqgQqihZ9NlrDgmzrsYVs5XsAl0WZu3Arr2u" +
                "ThgDdkhjf2zdU35Lj6GL7dWQbcDY0o+q3ecOJZOkFrzb3fBOz5Fp3i9zabH1jg4p" +
                "jO2TnT6F/Q9ihGnET1TS09NOl1ud+IFb6WpmxBz7x9EwmMJDJkWMPiW+IyoW9sWl" +
                "ljLABjFJgdJfYU38hAk4XI8sF8OnjYx3RH9LB7NztujNkXIem+ATn33PVE3tLMBD" +
                "c36+wm2iG4IopLRUIHgHYxwznVwxsh/KeH1Co7GkEJQmRgTBF9mPpluuTgZOH8dj" +
                "6Z3LfGxCbNPUUQk2NdncLRSqzHp7avj13KgV93Chu0MC/qf3WerzNFoxtVtMhMTK" +
                "IH+Y57qCw6m7IJnlkrIhYHx09iRl+QKCDZfWQrwuJtE5uuQ9VY8xe66L2Q5rEmSJ" +
                "r6jGcXx2UVNbKVhdSBPTMUG95P9mb9Tz/n/Iy9XYUnvUA2EwYZ3x8COcH3Vklvi1" +
                "kZhFnKuyxsVKofkJioMmBroqbvTBez8ZjtA92XF/v1RFvgMxg8j3Z7TgzhPXD41G" +
                "4SGFKF2vVgvpbbq9sudB65GZ2G/g1jAB3kxaZFm+9lKKqEMisHvAY3YgBdFXQKDu" +
                "QTYFG4y/eaI6lSCFG0H30O8kZCnGz3zCmELJsobxg3z0nOtYmNbJ90mHPqybWv8g" +
                "s93njtpv6pElVHod794f8AhqSzKv7fa8zRmoAtuomVIJ3X/us9q8WJGA5mHWVg66" +
                "yguV6LuGafTP5eN2R+1o08+wpVa/N8MYcgq69KkN+47F+f4m0CyqLV/hyxOgd+xS" +
                "AjTS/xXgGkEWd39qI0eWzMlN04oH3hbPiJYWtU823OwRnfQJEcIHGIKIT2R/4Ib9" +
                "CzTO99UYxDQlFXBgHMxKBiuzYGDwhda5e15ZSjYwggVeBgkqhkiG9w0BBwGgggVP" +
                "BIIFSzCCBUcwggVDBgsqhkiG9w0BDAoBAqCCBO4wggTqMBwGCiqGSIb3DQEMAQMw" +
                "DgQIJidHHEHg0oQCAggABIIEyBGulcTGql98WP7ABJ+Cin09P53EQf2yG7pG39hB" +
                "GzQH0NesqSDh8Twkn4Mb9vfTCTTVivUE61sp/s2eqtBLjp1KHHtPMDLlHruS/h11" +
                "Kx+P0/2rigbecZLtOJyKgaJQd5asdJuStAQ82GUXwtZNYtMRvvyTLG46ZU7CXg0N" +
                "8462eSywqUumYkfNU+SOYQk8t4AUEM87gseP3Q0KcGMbtSskS/LpDFh1JdJfvtBM" +
                "uwpl+CFr3Yvf1dNk30f+HDI3/61IlrqYgzZDAq0xpIHyF3DD/rG3Es8mHj6K3Fsf" +
                "63ENJT3ToRprDxbthkbuA6CZDubj757YkUCQORgy44cY3clsXAnLU2+7xYQYVjcD" +
                "jwT04rV9/udRvKstjft5L2qrLqxHmw5VJkc1vDxFcq7iMTrgWzWd7fwbIMEkPP0I" +
                "nehEUZq00Q3MJW1/cYzuB+pVEsKhszGztEnbjWnGXgoHetV9ahA4qyVshxJfV4Qo" +
                "G4i0O3EPhiJUo1ggnZTNshNMEdo61qZJja609zNvIFcKdKG4F78gNyxkZ0Dd5rnS" +
                "EFQWOiCgwSnnrulWklaemeS2w1IeAdJ/Qw5XfKhpDR9iff7wF0RTNrQZequWyHcC" +
                "GBRamP6m7GVOH2AUoX/AFIXpo9m9JhMAa4yFf5n1X+Xc63YX7dxLXj/5IIH7vmxz" +
                "LcYxjvT5hjtjKPjKkzlIswJCwvBV1QOyV09dr0xtvgZVNMATBKJd26fgfjsx/ABR" +
                "bR382Z9Z5EG/CoBIpdNhJXqrv4ipfMPmK1EU7pSq/hkq7o923bxXoaSoc6WWCGMs" +
                "XKa51N8slpiQVaQfGtuKRfE6Aw45wDfLsrvNroUIdvUDLHtdl8cmMWztsze8leCb" +
                "xue+29ojsyvv5xaaTtarQdyyakogZ7Tx7tYiM+9wlgocfvmAmR2243T5bpq459/4" +
                "K2mpxkkDphZlgVoJabRFwrMsaWpd3phS5AxLwebjoH0H55pHTiKIUQh/h33jMMv3" +
                "3dP7CZGWmWT6mC84UgRygcCFiYgDWYjoqetm47agy3mNooZVP94oPAMfqdBnCfhq" +
                "qRbBmil6t7cPIdiEPbGTXbpODUTsSQVfLfyfqOcanKrA1sFvlg1qbnWxwzifSlet" +
                "QxW2+xVIuEfzp3X2mWuh6c5sWYl2Pl6wfmnxuE/r0C6CJFQAwJi65wpkppHh+S6o" +
                "JnD8xQkolLge0fIuimDlX/3FRzI1DoZmwv0cfeyusN1SiHRQyV4AJDhUrAd3dZy6" +
                "y49p6BZk4uqOX38raxyCGAiII5XRz+Gil+I7i67672BDrRHoIH9pWUN1J+o3vTBg" +
                "USLzBv3Bea38Fv4Mo929dsMvK+Jnt9TAZvVk2p/lWAqUrV8llGDC74cJSyVKebda" +
                "vdB0ILHDR9VGcyOLWUdaz/mmvyL85qUgOvuaQVzj2YtctrcoPv3i7unAINVisE76" +
                "dSCP6agit8DdUZkqYBXtgq7hJtTgXM6rzYG3DVe/KQPLVKGkpv6n+TXnFZbEDbk1" +
                "o6QX5FW6cpKtDb9i7ZZ2ckrATeMCupPrFvJyj2DEnTkQxkxfO683Mc4X4db9BzH3" +
                "Wfu31UgbKoZTau2Wk5ZzMfI+9USCpDu8xlXA3fmEPvvd7POIpIgywNl/WjFCMBsG" +
                "CSqGSIb3DQEJFDEOHgwAcwBlAHIAdgBlAHIwIwYJKoZIhvcNAQkVMRYEFOaTn0PH" +
                "p6iQlITuY9s8WU7n4YxHMDEwITAJBgUrDgMCGgUABBTl2VhWbV55L/F9Hgxe12rS" +
                "nDdeRgQINmlKQT9sfvICAggA"
        )
    }

    val ROGUE_P12: ByteArray by lazy {
        Base64.getDecoder().decode(
            "MIIJjAIBAzCCCVIGCSqGSIb3DQEHAaCCCUMEggk/MIIJOzCCA9cGCSqGSIb3DQEH" +
                "BqCCA8gwggPEAgEAMIIDvQYJKoZIhvcNAQcBMBwGCiqGSIb3DQEMAQMwDgQIxO4G" +
                "ZNqXw+4CAggAgIIDkAPE7J4LTLDYremxer39uA7Aa0BdPTyauRKre7hBwiwTyc2Y" +
                "X9U5UdBN5QJlXxt5194lv/a2yoGB2ND8t0jfnIByEzY+ntA054arAtO2uBsPIV3a" +
                "uN0aUR4zS2zbkDjBnZnGJqb1jDEMnHRxjGFhuPe1r5l4RYtX7M67EBcp4PslwGsc" +
                "u1H5R1oTFoa75OUrcVxm66B9hR4V+9NEj8G93Sek2eMaR0FRWqHHONLYoWp/Cj+g" +
                "elxW2s4DS+dJAL8u3wy5l4G1fmExKjThsV7bNkv11M58yVz/aMfsCfC1VTlMiLey" +
                "qtvGj8sudIPR7VVzsCPZQkMpoWcW6vstkkDvsUuYXE+RbZgwyxWhxY3Q74flvvZk" +
                "iyBYDT2qzeghIsHymtciLIoQ8euaT0as0DdeF1sHFIcJ6u9v4D63T+VgsDL8a6Zb" +
                "mm8gWbuK2tNaPA5nkoZ0JWp6FPklaL72CQ6Uc2pWh+50blobBNk+lyo1bCM/Bpvr" +
                "pmky8UIuLD+x6lgL8WqjPy5pGKb8c8/x7Tgc/v97LrGUw8OvpJc26haS6BDC3sWt" +
                "dISvGF/2teTNbMymBq3d8eQGcUzNhg92z5CLtbikVXikQDlrWkGu65isx7gw+ZVx" +
                "M98NtYTSD8qI5vzAe803FBFfpnnqNeJtCk13m7k61OBTu65DVt8ukvhOUTszEut+" +
                "s1P++dhZdeIdcqq5x5H5a9rjeQFm1E7lzN1auYaweZ0J/1OzvPHIcr35EZbZq1mn" +
                "7jVAfwcdwhfl1gcJYF5MprZtGNZO72dfftTwTVQz9YtSyeHK27kV7y8krBA8bvyp" +
                "AOVyZiqFOZQS1074LmlRKDbJDTrMKYCR5b7LrTCyRHkiffBozLjtGUebODS/dqRr" +
                "cHE2up5FdZsBE9hwb49755kc/AtcSyE1V2DfT8jlb9eACv1mVwJdolpi8yYApo5I" +
                "wesrM4MiM7KxlzIuP5XUQBCp5+nFnWmPNALx3mPmN+3uPPlcpfTHpa+9nPQs9BYl" +
                "rWFIigGfCHp72dZd8myIkXKq39T/FSa9mDKQdPO+sQFvdyHDhnAwWCje2xUN7nD/" +
                "tfgWaRarC/XG2mGDO6lLiAVzXXfzAWYTR+dpt7GGXKR8eprkRTOLG+OFs0WN1uoo" +
                "OrRUH/V71ysqys7CdCj0QhPws2NUc1dY066xm1KAsCxBUWXjLD3dGrQRMg5FvcSu" +
                "fzRnKb76tNJokA1cZDCCBVwGCSqGSIb3DQEHAaCCBU0EggVJMIIFRTCCBUEGCyqG" +
                "SIb3DQEMCgECoIIE7jCCBOowHAYKKoZIhvcNAQwBAzAOBAiWWszl3kkCNwICCAAE" +
                "ggTIMfB+R8D9YwfxoyM51LkYYnFfloZiLU81mq8U6dkCFlJ9fSFVMAZGCCXnjdT1" +
                "GDOzWwFdA/e6e0opb6qJEj+v3iiTGJ9EMwFJN4wYSoH8L6D0/AIelS/v+QaeRlU5" +
                "H6jwqVixrLleD/4qySlz1EdKTQBLmqtZ7R7l4h0YgBAyx9EvZ5VISj/zQiSNWYYT" +
                "CNVyZu8rU76qg2XU/i9P4WAimux4q1+HNWkYka70LKbxNDsjgRD5rVn58k4y9qfb" +
                "Qq2pIHsLzJhRM6Sg7yi1bGpqyGlNGQNL3bZyKs+w+fhdV9NkD+o9tP8BmkivtJ/Q" +
                "0aC6O3nKOznq2BZ4FT1s+lj+EcnHWaKSUf9j3osLCMJJJFrCs83ffCWwztLXilLE" +
                "XzgNxXUc5BVc5C04pI6SC8a8MupDzbBz7zh6NSB+EHxCKZLtpKSp9sboDaco14QU" +
                "j6lt8J9jycltpE3u2tQgl2VaMGAag8+kp1Z47LCoW/JEc0l0MDn2Pr4bvrYOk69E" +
                "t8/NywtKNrc2I4p+mHgo8fSW1jSc/QXPmUcwiOBTrIwP0YFOT8m6hG9d0tkhyZXa" +
                "laN1R/j1ZOFcE9wkZVCjkpBac6Ufg6zZWRIu6Ij7DoGxJ6Qxbkimor2TRAiDhd2Z" +
                "wMaQzf4GaJSAnP5qAQGkDP+802SmfFuywuqhC+zBUDBLnjkksogXYShseF7NZX9u" +
                "v0WXga8G5152EGxC7iuMd7qnoIv+ynLt6jDdYaV8H+v4gk/5Y7wxsU0NnaOtRpip" +
                "VlrwBMJOuyf9WBSwh+NjjTqvPOrzFT4HraA8tGNL6lsN28Uo4euHhG8gWmBkrtc3" +
                "xebsShzPnv8e/AcrVXqg7jIsEgw1tug0SJpx0tKylv2Vj0GqK3Fcy25d8ER2R8xA" +
                "qUEpShIN3uW0YvIFOTBuKuyJXTHCm45RZgMQ9jNHdAQQiLibX4YJKLpq42/Sn7d1" +
                "OHyUfVMGPhWvB5hiPj+akrIF9mleqHBPwRCd4VjOUr8c2Jk92lWiGpIk0xWVzg3I" +
                "PGUbwLU5Rzm0v3ztorC6hndtGux3xdccMtJPgdpwyVOaJ614eY0HY38k+s3MbyKf" +
                "a4ESyihLDjIca1L1IN3u7uRmrhKeUK8Un+5dU1E+rRoIp5Ycm/rDwJ2IQfLOxe6H" +
                "kzcCf8aXdyYNx1oKLed71MurlTIx2Zx7pgZI/965ccYcJXq31BxZlqhFDBSrc9AI" +
                "UPSdKBruUHfC6b4Kgi6Bzft/ZDb/rfoyWZqExHGnCiBV195bQ6iKzxKKVvWDLvSl" +
                "6306KsTd5LoBI1sX14pF3q+ePKOw15X30ILiZXqig0+GPTYbU5GG+mty7wl+NxKe" +
                "eEQK2+K+uI1sUhWtfWNGfiSE+8nqyfICRdhQad1V2EoGd0lpATBpLHHn8z1AM3ob" +
                "QUXjs8qQrhDAaMLCTMuiwGDjA+2EwW5NYAUKvuoC+8nh4sz1QEI5VTgpdY6X22t3" +
                "rq7ZsxAt5wRRh8T2+Y2RECq8U5bWlDriG/Xh5aCiQHQQsyzygXG2vU9v1a7alSo7" +
                "xm6AgNZA6FBLATUh9Z5xA1omDDQLWn7vXttEWUBDCX0tM0yH1VP6fGVbvUKwLQFY" +
                "F2dSJLGQjlVaLNhP3N+V/y1Yw+tyTR/W4mwWMUAwGQYJKoZIhvcNAQkUMQweCgBy" +
                "AG8AZwB1AGUwIwYJKoZIhvcNAQkVMRYEFDA5POvkTCdOgbWyRbIyMVS1yvyeMDEw" +
                "ITAJBgUrDgMCGgUABBTJjzE08B3yiq/JwVV5gDm3hduFtQQIa+jhc/3t8coCAggA"
        )
    }

    val NO_KEY_P12: ByteArray by lazy {
        Base64.getDecoder().decode(
            "MIID/AIBAzCCA8IGCSqGSIb3DQEHAaCCA7MEggOvMIIDqzCCA6cGCSqGSIb3DQEH" +
                "BqCCA5gwggOUAgEAMIIDjQYJKoZIhvcNAQcBMBwGCiqGSIb3DQEMAQMwDgQI4u/o" +
                "Z/fZb6UCAggAgIIDYHLa7hxBXfnuQ3vq3kWLb8bconCnxr6ciBbPnO4ycQUelQJe" +
                "O0ikA2dQI4AHEWCGK+6bZ+dH3n3yLWurl7ry9tD5pciXwLendiA2NvugYcHQROub" +
                "5SWZw9Xy+acaXC/U6ItJkQkRwCSRu9kolLWcY2C2q/Es8uvpjC4tyW7Vi5ip/yAw" +
                "NhWwxo9VuKy770KveucCO/X2G/lxW20CwXUtno+g27g1Y+PspJQ/s2H8auMX+M2t" +
                "mf6dk5XlZkBEsW/l4Am1LMT7VVzKfyjR+f4e88IaurpJInQF3NExEJWsJZNwJ4hN" +
                "I/BV0pybi7kSQQeeXSyBXRwVXuuqr9lVRJiYHBoCTI1X+bfEGD9M4CqyY3abaGWD" +
                "X0T82Hj7k6zWNX9TBSKiuafvHGhqDxmGDpMoPpaarAZ4tFhZ8ygy6jbP5xnikUpO" +
                "ps04YWTFRMIEio8F7eX18zqynKmpOvTcdIqyaKdBh6Km5OXb02hIv9RNx0QzYRfm" +
                "ev22bRkJ8n51TTuOzA78qECgb7BPCxB1wad1+vtQItWnq/0IjNcB+RqGHUwFCbNS" +
                "DXCvK38kE6+mCQ3iVb+cngh8mgSz41xuArBhCFO9RhCrHebLyg1hNyvcpmayok80" +
                "zXqTXXufNCPuAMDsRw6bRGVedtNTnjzBRHbz3H+9vWq0EjTL3gngsUWYIzGNyKy6" +
                "Y3QazY9wm0+tKObi2sMQ0OBJgRzo40BEFUFD9SKTinzdGyZgXAhJHsCbLcR/Kq9D" +
                "ZEJFgeexH1qhzNEzEhXM4eqpGjDepMJWT9Cik+SbHL4xXmbvZ/ncuTY8eXjJNK2h" +
                "oXgsSAhgupqClgSgKMTtkB8gZ7AfR3sOQMNovKzTkPHScDVApHIpGOT1RVM2jeEw" +
                "OlicvBZXI6A3OhtQ59M6EtV8InRAM1dbRddxXgsm/ny+VY1VMNPJPl6uus7twn8X" +
                "+FeV7jVUVpCUVvxat49LDONp2IxQScX6uXPXY4NiXzAcvwYvAgyT5HSFuquMGyJZ" +
                "mr8FXRRGamV71fXTzNDV7M1I4MaBvfHeKEiOIVcORNPvzKny04bTOlbwEtK/mQuj" +
                "p9xv+hheZbfSgRSb1sLL9pKATkv6rgaSw0Myk0cS9R6smVE/v/DLQA+JlUZWc8Js" +
                "ekmAn4l4QmqjyBc88TAxMCEwCQYFKw4DAhoFAAQUS2JLnuVJhh9zkijvtVtVNz2h" +
                "KdMECONDI6vucRMDAgIIAA=="
        )
    }

    private fun pem(base64Body: String): String =
        "-----BEGIN CERTIFICATE-----\n" + base64Body.chunked(PEM_LINE_LENGTH).joinToString("\n") +
            "\n-----END CERTIFICATE-----\n"

    private const val PEM_LINE_LENGTH = 64
}
