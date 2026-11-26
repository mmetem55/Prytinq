/* Original code for this Android project, NOT from Gutenprint. */
#include <gutenprint/gutenprint.h>
#include <string.h>
#include <stdio.h>

extern const stp_vars_t *gp_current_vars;

static const char *special_options[] = { "PageSize", "MediaType", "InputSlot", "Resolution", "OutputOrder", "Quality", "Duplex", "Collate", NULL };

static int is_special_option(const char *name)
{
    int i;
    for (i = 0; special_options[i]; i++) if (strcmp(name, special_options[i]) == 0) return 1;
    return 0;
}

const char *gp_ppd_default(const char *option_name)
{
    static char buf[64];
    stp_parameter_list_t params;
    const stp_parameter_t *lparam;
    stp_parameter_t desc;
    const char *name = option_name;
    const char *ret = NULL;
    int fine = 0;
    if (!gp_current_vars || strncmp(name, "Stp", 3) != 0) return NULL;
    name += 3;
    if (strcmp(name, "iShrinkOutput") == 0) return "Shrink";
    if (strncmp(name, "Fine", 4) == 0) { fine = 1; name += 4; }
    params = stp_get_parameter_list(gp_current_vars);
    lparam = stp_parameter_find(params, name);
    if (!lparam || lparam->p_class > STP_PARAMETER_CLASS_OUTPUT || lparam->read_only || is_special_option(lparam->name) ||
        (lparam->p_type != STP_PARAMETER_TYPE_STRING_LIST && lparam->p_type != STP_PARAMETER_TYPE_BOOLEAN &&
         lparam->p_type != STP_PARAMETER_TYPE_DIMENSION && lparam->p_type != STP_PARAMETER_TYPE_INT &&
         lparam->p_type != STP_PARAMETER_TYPE_DOUBLE)) {
        stp_parameter_list_destroy(params);
        return NULL;
    }
    if (fine && lparam->p_type != STP_PARAMETER_TYPE_DOUBLE) { stp_parameter_list_destroy(params); return NULL; }
    stp_describe_parameter(gp_current_vars, lparam->name, &desc);
    if (!desc.is_active) {
        stp_parameter_description_destroy(&desc);
        stp_parameter_list_destroy(params);
        return NULL;
    }
    if (fine) ret = "None";
    else switch (desc.p_type) {
    case STP_PARAMETER_TYPE_STRING_LIST:
        if (desc.is_mandatory && desc.deflt.str) { snprintf(buf, sizeof buf, "%s", desc.deflt.str); ret = buf; } else ret = "None";
        break;
    case STP_PARAMETER_TYPE_BOOLEAN: ret = desc.is_mandatory ? (desc.deflt.boolean ? "True" : "False") : "None"; break;
    case STP_PARAMETER_TYPE_INT:
        if (desc.is_mandatory) { snprintf(buf, sizeof buf, "%d", desc.deflt.integer); ret = buf; } else ret = "None";
        break;
    case STP_PARAMETER_TYPE_DIMENSION:
        if (desc.is_mandatory) { snprintf(buf, sizeof buf, "%d", (int)desc.deflt.dimension); ret = buf; } else ret = "None";
        break;
    case STP_PARAMETER_TYPE_DOUBLE: ret = "None"; break;
    default: ret = NULL; break;
    }
    stp_parameter_description_destroy(&desc);
    stp_parameter_list_destroy(params);
    return ret;
}
